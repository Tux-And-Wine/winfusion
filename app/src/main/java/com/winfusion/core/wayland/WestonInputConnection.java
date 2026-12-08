package com.winfusion.core.wayland;

import android.content.Context;
import android.os.Build;
import android.text.InputType;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.SurroundingText;
import android.view.inputmethod.TextAttribute;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;

/** Focusable bridge between Android IMEs and Wayland text-input-v3. */
public final class WestonInputConnection extends View {

    public interface Callback {
        void onTextUpdate(@Nullable byte[] preedit, int cursorBegin, int cursorEnd,
                          @Nullable byte[] commit);
        boolean onKeyEvent(@NonNull KeyEvent event);

        /**
         * 抢在输入法之前接住物理键盘的按键（见 {@link #dispatchKeyEventPreIme}）。
         *
         * @return true 表示已转发给容器，事件到此为止，不再交给输入法
         */
        boolean onPreImeKeyEvent(@NonNull KeyEvent event);
    }

    /**
     * 镜像最多留多少个字符。输入法只关心光标附近的内容，把整篇文本都留着没有意义，
     * 而且长时间输入会让它一直长（这个 View 与容器同寿命）。超出就从头上裁。
     */
    private static final int MAX_MIRROR_CHARS = 1024;

    private Callback callback;

    /*
     * 容器侧文本的镜像。
     *
     * wine 不会把窗口里真实的文本回传给我们（它从不调 set_surrounding_text，
     * 也没有别的通道），所以这只是一份「本次输入法会话里我们以为的内容」。它的作用是
     * 让输入法拿到 surroundingText / selection / composing 这些上下文——中文输入法
     * 需要这些做分词与候选，拿不到就会退化成逐字直写。
     *
     * 不保证与容器一致：容器里的程序自己改了文本，我们不知道。所以每次收键盘都清掉，
     * 下一次会话重新记。
     *
     * 只在主线程访问（InputConnection 的回调与 showKeyboard 都在主线程）。
     */
    private final StringBuilder mirror = new StringBuilder();
    /** 镜像里的光标位置，UTF-16 序号。 */
    private int mirrorCursor;
    /** 合成区起点，-1 表示没有正在合成的内容。 */
    private int composingStart = -1;
    /** 合成区长度。 */
    private int composingLength;

    public WestonInputConnection(@NonNull Context context) {
        this(context, null);
    }

    public WestonInputConnection(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setAlpha(0f);
    }

    public void setCallback(@Nullable Callback callback) {
        this.callback = callback;
    }

    public void showKeyboard() {
        /* 已经拿到焦点就不要再 restartInput：那会重建 InputConnection，
         * 输入法那边会闪一下，正在合成的内容也跟着丢。 */
        boolean needRestart = !hasFocus();
        requestFocus();
        InputMethodManager manager = (InputMethodManager)
                getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager != null && needRestart)
            manager.restartInput(this);
        /* requestFocus 之后 IMM 那边的 served view 要下一帧才跟上，弹的动作照旧排到
         * 主循环后面，不要同步做。 */
        post(() -> showIme(manager));
    }

    /**
     * 弹输入法。
     *
     * <p>API 30 起走平台的 {@code WindowInsetsController.show(Type.ime())}——这是现在唯一
     * 没有被弃用的路子：{@code InputMethodManager.SHOW_IMPLICIT / SHOW_FORCED} 两个常量已经
     * 标掉，而 {@code showSoftInput(View,int)} 又必须要一个 flags；androidx 那两层
     * （{@code ViewCompat.getWindowInsetsController} 与
     * {@code WindowInsetsControllerCompat.toWindowInsetsControllerCompat}）也都弃用了。</p>
     *
     * <p>28 / 29 上没有这个接口，回落到 {@code showSoftInput(View, 0)}：方法本身没被弃用，
     * 只是不再有可以传的 flag 常量，传 0 就等价于原来的 SHOW_IMPLICIT 里"已经被看着算隐式"
     * 的那一档。</p>
     */
    private void showIme(@Nullable InputMethodManager manager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindowInsetsController();
            if (controller != null) {
                controller.show(WindowInsets.Type.ime());
                return;
            }
        }
        if (manager != null)
            manager.showSoftInput(this, 0);
    }

    public void hideKeyboard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindowInsetsController();
            if (controller != null)
                controller.hide(WindowInsets.Type.ime());
        } else if (getWindowToken() != null) {
            InputMethodManager manager = (InputMethodManager)
                    getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (manager != null)
                manager.hideSoftInputFromWindow(getWindowToken(), 0);
        }
        clearFocus();
        resetTextSession();
    }

    /**
     * 丢掉镜像与合成状态。收键盘、视图拆掉时都要调：镜像跨会话没有意义，
     * 留着反而会让下一次的上下文从一开始就是错的。
     */
    private void resetTextSession() {
        mirror.setLength(0);
        mirrorCursor = 0;
        composingStart = -1;
        composingLength = 0;
    }

    @Override
    protected void onDetachedFromWindow() {
        resetTextSession();
        super.onDetachedFromWindow();
    }

    /**
     * 抢在输入法之前接住物理键盘的按键，转发给容器。
     *
     * <p>Android 的按键派发链是 {@code nativePreIme → viewPreIme → 输入法 → … → viewPostIme}，
     * 而 {@code Activity.dispatchKeyEvent} 在**最后**那一级。只要输入法处于活动状态，**字符键的
     * 按下就会被输入法这一级消费掉**（它拿去产生文本），Activity 只收得到抬起——容器里看到的
     * 就是"这个键从没被按下，却时不时松开一次"，游戏里按了完全没反应。
     *
     * <p>为什么症状看起来是"只有一部分键失灵"：输入法只碰字符键。回车、退格、方向键、Delete
     * 这些它不管的键照旧走 {@code dispatchKeyEvent}，一直是好的。
     *
     * <p>这个 View 本身就是让输入法常驻的那一个（{@link #onCheckIsTextEditor()} 为真 + 提供
     * {@link InputConnection}），所以焦点在它身上时，{@code viewPreIme} 那一级必然经过它——这是
     * 整条链里唯一比输入法更早的位置，也是最可靠的一个。
     */
    @Override
    public boolean dispatchKeyEventPreIme(KeyEvent event) {
        Callback current = callback;
        if (current != null && current.onPreImeKeyEvent(event))
            return true;
        return super.dispatchKeyEventPreIme(event);
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Nullable
    @Override
    public InputConnection onCreateInputConnection(@NonNull EditorInfo outAttrs) {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT |
                InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI |
                EditorInfo.IME_FLAG_NO_FULLSCREEN |
                EditorInfo.IME_ACTION_NONE;
        /* 光标位置：有些输入法靠这两个值决定候选窗往哪摆、要不要自动大写。
         * 这里只能给镜像里的位置，容器里真实的光标我们拿不到。 */
        outAttrs.initialSelStart = clampCursor();
        outAttrs.initialSelEnd = outAttrs.initialSelStart;
        return new BridgeConnection(this);
    }

    /** 光标夹进镜像范围（镜像被裁过之后旧的光标可能越界）。 */
    private int clampCursor() {
        mirrorCursor = Math.max(0, Math.min(mirrorCursor, mirror.length()));
        return mirrorCursor;
    }

    /** 镜像超长就从头上裁，光标与合成区跟着往回挪；合成区被裁掉就丢掉合成状态。 */
    private void trimMirror() {
        int excess = mirror.length() - MAX_MIRROR_CHARS;
        if (excess <= 0)
            return;
        mirror.delete(0, excess);
        mirrorCursor = Math.max(0, mirrorCursor - excess);
        if (composingStart >= 0) {
            composingStart -= excess;
            if (composingStart < 0)
                composingStart = -1;
            else
                composingLength = Math.min(composingLength, mirror.length() - composingStart);
        }
    }

    private static int utf8ByteCount(int codePoint) {
        if (codePoint < 0x80)
            return 1;
        if (codePoint < 0x800)
            return 2;
        if (codePoint < 0x10000)
            return 3;
        return 4;
    }

    /**
     * 前 length 个 UTF-16 字符对应的 UTF-8 字节数。
     *
     * <p>zwp_text_input_v3 的 cursor_begin / cursor_end 是**字节**偏移（wine 直接拿它去
     * {@code RtlUTF8ToUnicodeN} 截断），而输入法给的是 UTF-16 序号，所以要换一次。
     */
    private static int utf8PrefixBytes(@NonNull CharSequence text, int length) {
        int end = Math.max(0, Math.min(length, text.length()));
        int bytes = 0;
        int i = 0;
        while (i < end) {
            int codePoint = Character.codePointAt(text, i);
            bytes += utf8ByteCount(codePoint);
            i += Character.charCount(codePoint);
        }
        return bytes;
    }

    /** 把当前的合成区（如果有）作为 preedit 发给容器，光标位置一并换成字节偏移。 */
    private void sendPreedit() {
        Callback current = callback;
        if (current == null)
            return;
        if (composingStart < 0) {
            current.onTextUpdate(new byte[0], 0, 0, null);
            return;
        }
        String composing = mirror.substring(composingStart,
                Math.min(composingStart + composingLength, mirror.length()));
        int cursor = utf8PrefixBytes(composing, Math.max(0, mirrorCursor - composingStart));
        current.onTextUpdate(composing.getBytes(StandardCharsets.UTF_8), cursor, cursor, null);
    }

    /** 把一串字符提交给容器（镜像之外的那一份，由 wine 负责往窗口里塞）。 */
    private void sendCommit(@NonNull CharSequence text) {
        Callback current = callback;
        if (current == null || text.length() == 0)
            return;
        current.onTextUpdate(new byte[0], 0, 0,
                text.toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 提交串里这个字符用 US 布局的哪个键打出来。
     *
     * <p>容器合成器的键盘布局默认就是 {@code us}（见 WestonConfig.DefaultXkbLayout），
     * 所以这里按美式布局建表。返回 0 表示按不出来（中文、全角符号等），调用方走文本通道。</p>
     */
    private static int asciiKeyCode(char c) {
        if (c >= 'a' && c <= 'z')
            return KeyEvent.KEYCODE_A + (c - 'a');
        if (c >= 'A' && c <= 'Z')
            return KeyEvent.KEYCODE_A + (c - 'A');
        if (c >= '0' && c <= '9')
            return KeyEvent.KEYCODE_0 + (c - '0');
        switch (c) {
            case ' ': return KeyEvent.KEYCODE_SPACE;
            case '\n': return KeyEvent.KEYCODE_ENTER;
            case '-': case '_': return KeyEvent.KEYCODE_MINUS;
            case '=': case '+': return KeyEvent.KEYCODE_EQUALS;
            case '[': case '{': return KeyEvent.KEYCODE_LEFT_BRACKET;
            case ']': case '}': return KeyEvent.KEYCODE_RIGHT_BRACKET;
            case '\\': case '|': return KeyEvent.KEYCODE_BACKSLASH;
            case ';': case ':': return KeyEvent.KEYCODE_SEMICOLON;
            case '\'': case '"': return KeyEvent.KEYCODE_APOSTROPHE;
            case ',': case '<': return KeyEvent.KEYCODE_COMMA;
            case '.': case '>': return KeyEvent.KEYCODE_PERIOD;
            case '/': case '?': return KeyEvent.KEYCODE_SLASH;
            case '`': case '~': return KeyEvent.KEYCODE_GRAVE;
            case '!': return KeyEvent.KEYCODE_1;
            case '@': return KeyEvent.KEYCODE_2;
            case '#': return KeyEvent.KEYCODE_3;
            case '$': return KeyEvent.KEYCODE_4;
            case '%': return KeyEvent.KEYCODE_5;
            case '^': return KeyEvent.KEYCODE_6;
            case '&': return KeyEvent.KEYCODE_7;
            case '*': return KeyEvent.KEYCODE_8;
            case '(': return KeyEvent.KEYCODE_9;
            case ')': return KeyEvent.KEYCODE_0;
            default: return 0;
        }
    }

    /** 这个字符在 US 布局上要不要按住 Shift。 */
    private static boolean asciiNeedsShift(char c) {
        if (c >= 'A' && c <= 'Z')
            return true;
        switch (c) {
            case '_': case '+': case '{': case '}': case '|': case ':': case '"':
            case '<': case '>': case '?': case '~':
            case '!': case '@': case '#': case '$': case '%': case '^': case '&':
            case '*': case '(': case ')':
                return true;
            default:
                return false;
        }
    }

    /**
     * newCursorPosition 的语义是「相对合成区起点的偏移」，按 Android 的定义换算：
     * 0 表示停在原处，1 表示插到刚提交的文本末尾，大于 1 表示再往后数几个字符。
     */
    private static int applyNewCursorPosition(int base, int inserted, int newCursorPosition) {
        if (newCursorPosition > 0)
            return base + inserted + newCursorPosition - 1;
        return base;
    }

    private final class BridgeConnection extends BaseInputConnection {

        private BridgeConnection(@NonNull View targetView) {
            super(targetView, true);
        }

        @Override
        public boolean setComposingText(@NonNull CharSequence text, int newCursorPosition) {
            int base = composingStart >= 0 ? composingStart : clampCursor();
            int end = Math.min(base + composingLength, mirror.length());

            mirror.replace(base, end, text.toString());
            composingStart = base;
            composingLength = text.length();
            mirrorCursor = Math.min(applyNewCursorPosition(base, text.length(), newCursorPosition),
                    mirror.length());
            trimMirror();
            sendPreedit();
            return true;
        }

        @Override
        public boolean setComposingRegion(int start, int end) {
            int length = mirror.length();
            int from = Math.max(0, Math.min(start, length));
            int to = Math.max(from, Math.min(end, length));
            if (from == to) {
                composingStart = -1;
                composingLength = 0;
            } else {
                composingStart = from;
                composingLength = to - from;
            }
            mirrorCursor = to;
            sendPreedit();
            return true;
        }

        @Override
        public boolean finishComposingText() {
            /* 合成区定稿：内容留在镜像里，只把容器那边的 preedit 清掉。 */
            composingStart = -1;
            composingLength = 0;
            sendPreedit();
            return true;
        }

        @Override
        public boolean commitText(@NonNull CharSequence text, int newCursorPosition) {
            int base = composingStart >= 0 ? composingStart : clampCursor();
            int end = Math.min(base + composingLength, mirror.length());

            mirror.replace(base, end, text.toString());
            composingStart = -1;
            composingLength = 0;
            mirrorCursor = Math.min(applyNewCursorPosition(base, text.length(), newCursorPosition),
                    mirror.length());
            trimMirror();
            /* 空提交只清 preedit。 */
            if (text.length() == 0) {
                sendPreedit();
                return true;
            }
            /* 纯 ASCII 走按键。
             *
             * 输入法提交的文本在容器里会变成 IME 合成消息（WM_IME_COMPOSITION），只有调
             * ImmGetCompositionString 的程序读得到；只认 WM_CHAR 的程序（不少游戏的自绘
             * 输入框）一个字符都收不到。按键是两条路都能到的通道，所以 ASCII 一律按键盘打。
             *
             * 两条通道只能选一条：这里已经按按键发完就不能再走 sendCommit，否则能处理
             * IME 的程序会把同一段文本插两遍。映射不了（中文、全角符号）才回落文本通道。 */
            Callback current = callback;
            if (current != null && typeAscii(current, text))
                return true;
            sendCommit(text);
            return true;
        }

        /**
         * 删掉光标前后各若干个 **UTF-16 字符**，并把这些删除动作变成退格键发给容器。
         *
         * @param byCodePoint true 表示传进来的长度按码位算（deleteSurroundingTextInCodePoints），
         *                    这时一个 emoji 只算一次删除，但镜像里要删掉整个代理对
         */
        private boolean deleteAround(int beforeLength, int afterLength, boolean byCodePoint) {
            int cursor = clampCursor();
            int before = countBackward(beforeLength, cursor, byCodePoint);
            int after = countForward(afterLength, cursor, byCodePoint);
            if (before == 0 && after == 0)
                return true;

            /* 删掉的那两段要先摘出来：退格键的个数要按**码位**数，
             * 一个 emoji 在容器里是一次退格就没了，按 UTF-16 长度发就会多删一个。 */
            String deletedBefore = mirror.substring(cursor - before, cursor);
            String deletedAfter = mirror.substring(cursor, cursor + after);

            mirror.delete(cursor - before, cursor + after);
            composingStart = -1;
            composingLength = 0;
            mirrorCursor = cursor - before;
            trimMirror();

            /* 容器那边没有"删除文本"这个接口（wine 的 delete_surrounding_text 是空实现），
             * 只能按次数发退格 / Delete 键，跟物理键盘同一条路。
             * 回调没挂上时也算这次删除已完成：镜像已经改过，回 false 让输入法自己再补一次
             * 退格，就变成删两遍。 */
            Callback current = callback;
            if (current == null)
                return true;
            int backspaces = codePointsOf(deletedBefore);
            int forwards = codePointsOf(deletedAfter);
            for (int i = 0; i < backspaces; i++) {
                if (!sendKey(current, KeyEvent.KEYCODE_DEL))
                    return false;
            }
            for (int i = 0; i < forwards; i++) {
                if (!sendKey(current, KeyEvent.KEYCODE_FORWARD_DEL))
                    return false;
            }
            return true;
        }

        /** 光标前 beforeLength 个「删除单位」实际占多少个 UTF-16 字符。 */
        private int countBackward(int beforeLength, int cursor, boolean byCodePoint) {
            if (beforeLength <= 0)
                return 0;
            if (!byCodePoint)
                return Math.min(beforeLength, cursor);
            int units = 0;
            int i = cursor;
            while (i > 0 && units < beforeLength) {
                i--;
                units++;
                // 低位代理后面跟着的就是它的高位代理，一起算一个码位
                if (i > 0 && Character.isLowSurrogate(mirror.charAt(i)) &&
                        Character.isHighSurrogate(mirror.charAt(i - 1))) {
                    i--;
                    units++;
                }
            }
            return units;
        }

        /** 光标后 afterLength 个「删除单位」实际占多少个 UTF-16 字符。 */
        private int countForward(int afterLength, int cursor, boolean byCodePoint) {
            if (afterLength <= 0)
                return 0;
            int available = mirror.length() - cursor;
            if (!byCodePoint)
                return Math.min(afterLength, available);
            int units = 0;
            int i = cursor;
            while (i < mirror.length() && units < afterLength) {
                int step = Character.charCount(Character.codePointAt(mirror, i));
                i += step;
                units += step;
            }
            return i - cursor;
        }

        private static int codePointsOf(@NonNull CharSequence text) {
            return Character.codePointCount(text, 0, text.length());
        }

        @Override
        public boolean deleteSurroundingText(int beforeLength, int afterLength) {
            return deleteAround(beforeLength, afterLength, false);
        }

        @Override
        public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
            return deleteAround(beforeLength, afterLength, true);
        }

        @Override
        public boolean replaceText(int start, int end, @NonNull CharSequence text,
                                   int newCursorPosition, @Nullable TextAttribute attribute) {
            /* attribute 是字体 / 样式，容器那边表达不了，只能忽略。 */
            int length = mirror.length();
            int from = Math.max(0, Math.min(start, length));
            int to = Math.max(from, Math.min(end, length));
            if (to == from)
                return commitText(text, newCursorPosition);

            /* 容器侧只能靠退格键删字符，删不了"光标之前任意一段"，所以按最常见的形态处理：
             * 输入法调这个接口时光标基本就在区间末尾（替换合成串、替换刚打进去的词）。
             * 把镜像光标挪到区间末尾，往回删掉整个区间，再提交新文本。 */
            mirrorCursor = to;
            return deleteSurroundingText(to - from, 0) && commitText(text, newCursorPosition);
        }

        @Override
        public boolean sendKeyEvent(@NonNull KeyEvent event) {
            /* 软键盘上的退格走这里（输入法没有合成串时），镜像要跟着减一个字符，
             * 否则下一次上下文就与容器错位。 */
            if (event.getAction() == KeyEvent.ACTION_DOWN &&
                    event.getKeyCode() == KeyEvent.KEYCODE_DEL) {
                int cursor = clampCursor();
                if (cursor > 0) {
                    /* 退格按整个码位退，不能把一个代理对劈成两半。 */
                    int before = 1;
                    if (cursor >= 2 && Character.isLowSurrogate(mirror.charAt(cursor - 1)) &&
                            Character.isHighSurrogate(mirror.charAt(cursor - 2)))
                        before = 2;
                    mirror.delete(cursor - before, cursor);
                    mirrorCursor = cursor - before;
                }
                composingStart = -1;
                composingLength = 0;
            }
            Callback current = callback;
            return current != null && current.onKeyEvent(event);
        }

        @Nullable
        @Override
        public SurroundingText getSurroundingText(int beforeLength, int afterLength, int flags) {
            int cursor = clampCursor();
            int from = Math.max(0, cursor - Math.max(0, beforeLength));
            int to = Math.min(mirror.length(), cursor + Math.max(0, afterLength));
            if (to <= from)
                return null;

            /* 合成区当作选区报出去：输入法就是靠这个判断哪一段还在候选状态。
             * 三个偏移都是相对返回的那一段文本算的。 */
            int selectionStart = cursor - from;
            int selectionEnd = selectionStart;
            if (composingStart >= 0) {
                int compFrom = Math.max(from, composingStart);
                int compTo = Math.min(to, composingStart + composingLength);
                if (compTo > compFrom) {
                    selectionStart = compFrom - from;
                    selectionEnd = compTo - from;
                }
            }
            return new SurroundingText(mirror.substring(from, to), cursor - from,
                    selectionStart, selectionEnd);
        }

        @Nullable
        @Override
        public CharSequence getTextBeforeCursor(int n, int flags) {
            if (n <= 0)
                return "";
            int cursor = clampCursor();
            return mirror.substring(Math.max(0, cursor - n), cursor);
        }

        @Nullable
        @Override
        public CharSequence getTextAfterCursor(int n, int flags) {
            if (n <= 0)
                return "";
            int cursor = clampCursor();
            return mirror.substring(cursor, Math.min(mirror.length(), cursor + n));
        }

        @Nullable
        @Override
        public CharSequence getSelectedText(int flags) {
            /* 容器侧没有选区概念，我们也不维护选区，如实回空。 */
            return null;
        }

        @Override
        public boolean setSelection(int start, int end) {
            int length = mirror.length();
            mirrorCursor = Math.max(0, Math.min(start, length));
            /* 光标挪出合成区就不算还在合成了，否则 preedit 会一直挂在老位置上。 */
            if (composingStart >= 0 &&
                    (mirrorCursor < composingStart ||
                            mirrorCursor > composingStart + composingLength)) {
                composingStart = -1;
                composingLength = 0;
            }
            return true;
        }

        @Nullable
        @Override
        public ExtractedText getExtractedText(@NonNull ExtractedTextRequest request, int flags) {
            int cursor = clampCursor();
            ExtractedText text = new ExtractedText();
            text.flags = 0;
            text.startOffset = 0;
            text.selectionStart = cursor;
            text.selectionEnd = cursor;
            /* 不做增量：partial 语义要求我们一直跟踪 token，容器里的文本随时会变，
             * 每次都全量给出去比维护一份假的增量状态可靠。 */
            text.partialStartOffset = -1;
            text.partialEndOffset = -1;
            text.text = mirror.toString();
            return text;
        }

        @Override
        public int getCursorCapsMode(int reqModes) {
            /* getCapsMode 是 API 29 才有的，minSdk 28，拿不到就如实回 0（不自动大写）。 */
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
                return 0;
            return android.text.TextUtils.getCapsMode(mirror, clampCursor(), reqModes);
        }

        @Override
        public boolean performEditorAction(int actionCode) {
            Callback current = callback;
            return current != null && sendKey(current, KeyEvent.KEYCODE_ENTER);
        }

        private boolean sendKey(@NonNull Callback current, int keyCode) {
            return current.onKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode)) &&
                    current.onKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
        }

        /**
         * 把一段纯 ASCII 按物理键盘的按键发出去。
         *
         * <p>只认 {@code WM_CHAR} 的程序收不到 IME 文本（见 commitText 里的注释），按键
         * 是它们唯一能到的通道。Shift 在这里自己按下/松开：按键通道不维护字符，只有键码。</p>
         *
         * @return true 表示这段文本已经按按键处理完（个别事件没送达也算处理完，不能再补发
         *         文本，否则会插两遍）；false 表示有字符按不出来，调用方走文本通道
         */
        private boolean typeAscii(@NonNull Callback current, @NonNull CharSequence text) {
            for (int i = 0; i < text.length(); i++) {
                if (asciiKeyCode(text.charAt(i)) == 0)
                    return false;
            }
            /* 走按键就没有 commit_string 替容器收尾了，先把可能还挂着的合成串清掉。 */
            sendPreedit();
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                boolean shift = asciiNeedsShift(c);
                if (shift && !current.onKeyEvent(
                        new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT)))
                    return true;
                boolean sent =
                        current.onKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, asciiKeyCode(c))) &&
                        current.onKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, asciiKeyCode(c)));
                /* Shift 不论按键成没成都要松开，留着不放会把容器的组合键状态带歪。 */
                if (shift)
                    current.onKeyEvent(
                            new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT));
                if (!sent)
                    return true;
            }
            return true;
        }
    }
}
