package com.winfusion.feature.input.overlay.gesture;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.function.Consumer;

/**
 * 双指手势的状态机。
 *
 * <p>双指只有两个手势，靠**运动**分辨（不是靠两指间距，也不是靠落下的先后）：
 *
 * <ul>
 * <li><b>两根手指一起滑</b> ⇒ 滚动（{@code TWO_FINGER_MOVE_SCROLL}，＝笔记本触摸板的双指滚动）；</li>
 * <li><b>一根按住不动、另一根滑</b> ⇒ 按下左键再拖（{@code TWO_FINGER_MOVE_DRAG}，也就是触摸板上
 * 那个"长按"：左键按住、光标跟着滑的那根手指走）。</li>
 * </ul>
 *
 * <p>判定规则（都按**累计位移**算，两个阈值见 {@link #TwoFingerMoveTolerance} 与
 * {@link #TwoFingerDragConfirmDistance}）：
 *
 * <pre>
 *   两根都动过 24px 以上            ⇒ 滚动（先满足者胜，之后这一手势内不再改判）
 *   只有一根动了 80px 以上，另一根 ≤24px ⇒ 长按
 *   两个都不满足                     ⇒ 继续等（多数是刚起手）
 * </pre>
 *
 * <p><b>判定只在同一帧的两根手指都到齐之后做</b>：{@code ACTION_MOVE} 会给每个 pointer 各生成一个
 * {@link Finger}，时间戳相同；若在第一根手指的 Move 里就判，第二根用的还是上一帧的位置，快速
 * 双指滑动会在第一帧被判成"只有一根在动"＝长按。见 {@link #processTwoFingerDown}。
 *
 * <p><b>长按期间左键由"手势"持有</b>：滑动的那根可以随时抬起、再放回去接着滑（放回去只重设参考点，
 * 不会重复按一次左键）；任意一根手指的移动都会驱动光标（哪根在动就跟哪根）。所有手指都离开
 * （或被 {@link #reset()} / 第三个手指打断）才松开左键。
 *
 * <p>滚动同理：一根手指抬起不结束滚动，剩下的那根接着滚，两根都离开才结束。
 */
public class FingerHandler {

    private enum State {
        IDLE,
        BLOCK,
        ONE_FINGER_DOWN,
        ONE_FINGER_MOVE,
        ONE_FINGER_MOVE_BLOCK,
        ONE_FINGER_MOVE_BLOCK_FINGER2_DOWN,
        TWO_FINGER_DOWN,
        TWO_FINGER_TAP_RELEASED,
        TWO_FINGER_MOVE_SCROLL,
        TWO_FINGER_MOVE_DRAG
    }

    public static final int DefaultMoveTriggerTime = 150; // ms
    public static final int DefaultMoveTriggerDistance = 10; // px
    public static final int DefaultTwoFingerTapTime = 200;
    public static final int DefaultTwoFingerChordTime = 100;
    public static final int DefaultTwoFingerReleaseTime = 100;

    /**
     * "这根手指算不算在动"的容错率，单位 px（累计位移，默认 24px ≈ 1.5mm）。
     *
     * <p>手指按在屏幕上不动时本身就有抖动，这个值就是留给它的余量：
     * 一根超过它 ⇒ 这根在动；两根都超过 ⇒ 判滚动。
     *
     * <p>调法：<b>长按老被判成滚动</b>（按住那根抖得多）⇒ 调大；<b>双指滚动老被判成长按</b> ⇒ 调小。
     */
    public static final int TwoFingerMoveTolerance = 24; // px

    /**
     * 长按的确认距离，单位 px（默认 80px ≈ 4~5mm）：一根滑出这么远、另一根一直没超过
     * {@link #TwoFingerMoveTolerance} ⇒ 判长按。
     *
     * <p>必须明显大于容错率才有分辨力（否则"两根一起滑"里稍快的那根会先越线）。代价是长按要滑
     * 出这一段距离才响应，所以它也是"手感"旋钮：想更跟手就调小，想更稳就调大。
     */
    public static final int TwoFingerDragConfirmDistance = 80; // px

    /**
     * 等"同一帧第二根手指"的上限，单位 ms：超过它还没等到（例如另一根的事件被别的控件吃了），
     * 就按现有数据判一次，免得手势一直悬着、什么都不发。
     */
    public static final long TwoFingerPendingTimeout = 400; // ms

    private final Consumer<Gesture> callback;
    /**
     * 诊断日志出口，可为 null。触摸板的判定过程靠它写进**应用自己的日志**（日志弹窗 /
     * {@code wine_logs.txt}）—— logcat 在不少设备上会把 DEBUG 级别整个丢掉，那边看不到东西。
     */
    @Nullable
    private Consumer<String> logger;

    private State state = State.IDLE;
    private int fingerCount = 0;
    private Finger downFinger1;
    private Finger downFinger2;
    private Finger lastFinger1;
    private Finger lastFinger2;
    private int releasedFingerId;
    private long firstReleaseTime;
    private int moveTriggerTime = DefaultMoveTriggerTime; // move: actionTime - downTime > clickTriggerTime (ms)
    private int moveTriggerDistance = DefaultMoveTriggerDistance; // move: distance > clickTriggerDistance (px)

    /** 长按（{@code TWO_FINGER_MOVE_DRAG}）里"驱动光标"的那根手指；-1 表示还没有。 */
    private int activeFingerId = -1;
    /** 长按：左键是否已经按下（由本状态机持有，抬起时负责松开）。 */
    private boolean dragButtonHeld = false;
    /** 长按：驱动光标的手指刚换过，下一次要发 START 让控件重设参考点（而不是继续算增量）。 */
    private boolean dragRebasePending = false;
    /** 上一次发给控件的手势坐标；收尾（FINISH）时即使是手指都抬起了也还有坐标可用。 */
    private float lastDragX;
    private float lastDragY;

    /** 双指待判定：这一帧（时间戳）已经收到几根手指的 Move。 */
    private long pendingFrameTime = -1;
    private int pendingFrameFingers = 0;
    /** 第二根手指落下的时间，用于 {@link #TwoFingerPendingTimeout} 兜底。 */
    private long twoFingerDownTime;

    public FingerHandler(@NonNull Consumer<Gesture> callback) {
        this.callback = callback;
    }

    public void setLogger(@Nullable Consumer<String> logger) {
        this.logger = logger;
    }

    public void setMoveTriggerTime(int time) {
        moveTriggerTime = time;
    }

    public void setMoveTriggerDistance(int distance) {
        moveTriggerDistance = distance;
    }

    public void reset() {
        if (state == State.TWO_FINGER_MOVE_DRAG)
            finishDrag();
        fingerCount = 0;
        clearFingerCache();
        state = State.IDLE;
    }

    public void handleFinger(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down && fingerCount >= 2) {
            processAdditionalFinger();
            return;
        }
        if (downFinger2 != null && state != State.BLOCK &&
                finger.getAction() != Finger.Action.Down && !isTrackedFinger(finger))
            return;
        switch (state) {
            case IDLE -> processIdle(finger);
            case BLOCK -> processBlock(finger);
            case ONE_FINGER_DOWN -> processOneFingerDown(finger);
            case ONE_FINGER_MOVE -> processOneFingerMove(finger);
            case ONE_FINGER_MOVE_BLOCK -> processOneFingerMoveBlock(finger);
            case ONE_FINGER_MOVE_BLOCK_FINGER2_DOWN -> processOneFingerMoveBlockFinger2Down(finger);
            case TWO_FINGER_DOWN -> processTwoFingerDown(finger);
            case TWO_FINGER_TAP_RELEASED -> processTwoFingerTapReleased(finger);
            case TWO_FINGER_MOVE_SCROLL -> processTwoFingerMoveScroll(finger);
            case TWO_FINGER_MOVE_DRAG -> processTwoFingerMoveDrag(finger);
            default -> throw new IllegalStateException("Unhandled state: " + state.name());
        }
        if (fingerCount < 0 || (fingerCount == 0 && state != State.IDLE))
            reset();
    }

    private void processIdle(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down) {
            clearFingerCache();
            fingerCount = 0;

            fingerCount++;
            downFinger1 = lastFinger1 = finger;
            state = State.ONE_FINGER_DOWN;
        }
    }

    private void processBlock(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down) {
            fingerCount++;
        } else if (finger.getAction() == Finger.Action.Up) {
            fingerCount--;
            if (fingerCount == 0) {
                clearFingerCache();
                state = State.IDLE;
            }
        }
    }

    private void processOneFingerDown(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down) {
            fingerCount++;
            lastFinger2 = downFinger2 = finger;
            state = State.TWO_FINGER_DOWN;
            twoFingerDownTime = finger.getActionTime();
            pendingFrameTime = -1;
            pendingFrameFingers = 0;
        } else if (finger.getAction() == Finger.Action.Move) {
            state = State.ONE_FINGER_MOVE;
            lastFinger1 = finger;
        } else if (finger.getAction() == Finger.Action.Up) {
            fingerCount--;
            callback.accept(oneFingerClick(Gesture.Stage.START));
            callback.accept(oneFingerClick(Gesture.Stage.FINISH));
            state = State.IDLE;
        }
    }

    private void processOneFingerMove(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down) {
            fingerCount++;
            lastFinger2 = downFinger2 = finger;
            state = State.TWO_FINGER_DOWN;
            twoFingerDownTime = finger.getActionTime();
            pendingFrameTime = -1;
            pendingFrameFingers = 0;
        } else if (finger.getAction() == Finger.Action.Move) {
            if (fingerDistance(finger, downFinger1) > moveTriggerDistance ||
                    finger.getActionTime() - downFinger1.getActionTime() > moveTriggerTime) {
                state = State.ONE_FINGER_MOVE_BLOCK;
                callback.accept(oneFingerDrag(Gesture.Stage.START, finger));
                lastFinger1 = finger;
            }
        } else if (finger.getAction() == Finger.Action.Up) {
            if (finger.getActionTime() - downFinger1.getActionTime() <= moveTriggerTime) {
                callback.accept(oneFingerClick(Gesture.Stage.START));
                callback.accept(oneFingerClick(Gesture.Stage.FINISH));
            }
            fingerCount = 0;
            clearFingerCache();
            state = State.IDLE;
        }
    }

    private void processOneFingerMoveBlock(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down) {
            fingerCount++;
            downFinger2 = lastFinger2 = finger;
            state = State.ONE_FINGER_MOVE_BLOCK_FINGER2_DOWN;
        } else if (finger.getAction() == Finger.Action.Move) {
            callback.accept(oneFingerDrag(Gesture.Stage.RUNNING, finger));
            lastFinger1 = finger;
        } else if (finger.getAction() == Finger.Action.Up) {
            fingerCount--;
            callback.accept(oneFingerDrag(Gesture.Stage.FINISH, finger));
            state = State.IDLE;
        }
    }

    private void processOneFingerMoveBlockFinger2Down(@NonNull Finger finger) {
        if (finger.getId() == downFinger1.getId()) {
            if (finger.getAction() == Finger.Action.Move) {
                callback.accept(oneFingerDrag(Gesture.Stage.RUNNING, finger));
                lastFinger1 = finger;
            } else if (finger.getAction() == Finger.Action.Up) {
                fingerCount--;
                callback.accept(oneFingerDrag(Gesture.Stage.FINISH, finger));
                state = State.BLOCK;
            }
        } else if (finger.getId() == downFinger2.getId()) {
            if (finger.getAction() == Finger.Action.Up) {
                fingerCount--;
                downFinger2 = lastFinger2 = null;
                state = State.ONE_FINGER_MOVE_BLOCK;
            }
        }
        // TODO: handle finger_3 here
    }

    /**
     * 双指待判定：两根手指都按着、还没判出是"滚动"还是"长按"。
     *
     * <p>这个状态下**不发任何事件**（除了双指轻点＝右键那条岔路），判定完成后由
     * {@link #evaluateTwoFingerGesture}/{@link #processTwoFingerMoveDrag} 接上。
     */
    private void processTwoFingerDown(@NonNull Finger finger) {
        if (!isTrackedFinger(finger))
            return;
        if (finger.getAction() == Finger.Action.Up) {
            updateLastFinger(finger);
            fingerCount--;
            if (isTwoFingerTap(finger.getActionTime())) {
                releasedFingerId = finger.getId();
                firstReleaseTime = finger.getActionTime();
                state = State.TWO_FINGER_TAP_RELEASED;
            } else {
                double moved1 = fingerDistance(lastFinger1, downFinger1);
                double moved2 = fingerDistance(lastFinger2, downFinger2);
                // 明显动过却一个事件都没发出去 ⇒ 记一行，用来区分"没反应"和"没收到事件"
                if (Math.max(moved1, moved2) > TwoFingerMoveTolerance)
                    log("双指没判定就结束了（甲 " + (int) moved1 + "px / 乙 " + (int) moved2 + "px）");
                state = State.BLOCK;
            }
        } else if (finger.getAction() == Finger.Action.Move) {
            // 同一帧只判一次。ACTION_MOVE 会给每个 pointer 各生成一个 Finger，时间戳相同；
            // 必须等这一帧的两根都到齐才判，否则会拿"另一根上一帧的位置"去比：快速双指滑动在
            // 第一帧就会变成"只有一根在动"⇒ 判成长按，而外面看到的就是"两根一起滑却长按了"。
            if (finger.getActionTime() != pendingFrameTime) {
                pendingFrameTime = finger.getActionTime();
                pendingFrameFingers = 0;
            }
            updateLastFinger(finger);
            pendingFrameFingers++;

            if (isTwoFingerTap(finger.getActionTime()))
                return;

            // 还没等到同一帧的第二根：等；等太久（另一根的事件被别的控件吃掉）就按现有数据判一次，
            // 否则手势会一直悬着、什么都不发。
            if (pendingFrameFingers < 2 &&
                    finger.getActionTime() - twoFingerDownTime < TwoFingerPendingTimeout)
                return;

            if (evaluateTwoFingerGesture())
                processTwoFingerMoveDrag(finger); // 判定当场就开始拖（按下左键，光标从这里起算）
        }
    }

    /**
     * 用两根手指的**累计位移**判定这一手势是滚动还是长按。返回 true 表示判成了长按。
     *
     * @return 判定为长按时返回 true
     */
    private boolean evaluateTwoFingerGesture() {
        double moved1 = motionOf1();
        double moved2 = motionOf2();
        double fast = Math.max(moved1, moved2);
        double slow = Math.min(moved1, moved2);

        if (slow > TwoFingerMoveTolerance) {
            // 两根都在动 ⇒ 双指滚动（笔记本触摸板语义）。之后不再改判。
            state = State.TWO_FINGER_MOVE_SCROLL;
            log("双指判定＝滚动（两根位移 " + (int) moved1 + "px / " + (int) moved2 + "px）");
            return false;
        }
        if (fast > TwoFingerDragConfirmDistance) {
            // 只有一根在动 ⇒ 另一根是"按住"的：按下左键再拖，光标跟动的那根走。
            boolean firstMoved = moved1 > moved2;
            activeFingerId = firstMoved ? downFinger1.getId() : downFinger2.getId();
            dragButtonHeld = false;
            dragRebasePending = false;
            state = State.TWO_FINGER_MOVE_DRAG;
            log("双指判定＝长按（按住那根 " + (int) slow + "px / 滑动那根 " + (int) fast + "px）");
            return true;
        }
        // 都不满足 ⇒ 保持"待判定"：多半只是刚起手，再滑一点就有分辨力了。
        return false;
    }

    private void processTwoFingerTapReleased(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down) {
            fingerCount++;
            state = State.BLOCK;
            return;
        }
        if (!isTrackedFinger(finger) || finger.getId() == releasedFingerId)
            return;
        if (finger.getAction() == Finger.Action.Move) {
            updateLastFinger(finger);
            if (!isTwoFingerTap(finger.getActionTime()) ||
                    finger.getActionTime() - firstReleaseTime > DefaultTwoFingerReleaseTime)
                state = State.BLOCK;
        } else if (finger.getAction() == Finger.Action.Up) {
            updateLastFinger(finger);
            fingerCount--;
            if (isTwoFingerTap(finger.getActionTime()) &&
                    finger.getActionTime() - firstReleaseTime <= DefaultTwoFingerReleaseTime) {
                callback.accept(twoFingerClick(Gesture.Stage.START));
                callback.accept(twoFingerClick(Gesture.Stage.FINISH));
            }
            clearFingerCache();
            state = State.IDLE;
        }
    }

    /**
     * 双指滚动：两根手指的**逐帧位移**累加成滚动量交给控件（控件再折成"格"）。
     *
     * <p>一根手指抬起**不结束**滚动——剩下的那根接着滚，抬起来的手指再放回去也接着滚，
     * 两根都离开才结束（{@link State#IDLE}）。放回去时只把它的参考点重置到落下位置，
     * 免得第一帧算出一个"从上一根手指位置跳过来"的巨大位移。
     */
    private void processTwoFingerMoveScroll(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Up) {
            fingerCount--;
            if (downFinger1 != null && finger.getId() == downFinger1.getId())
                downFinger1 = lastFinger1 = null;
            else if (downFinger2 != null && finger.getId() == downFinger2.getId())
                downFinger2 = lastFinger2 = null;
            if (fingerCount <= 0) {
                fingerCount = 0;
                clearFingerCache();
                state = State.IDLE;
            }
            return;
        }

        if (finger.getAction() == Finger.Action.Down) {
            // 手指重新放上来接着滚：占住空出来的那个槽位
            fingerCount++;
            if (downFinger1 == null)
                downFinger1 = lastFinger1 = finger;
            else if (downFinger2 == null)
                downFinger2 = lastFinger2 = finger;
            else
                fingerCount--;
            return;
        }

        Finger lastFinger;
        if (downFinger1 != null && finger.getId() == downFinger1.getId()) {
            lastFinger = lastFinger1;
            lastFinger1 = finger;
        } else if (downFinger2 != null && finger.getId() == downFinger2.getId()) {
            lastFinger = lastFinger2;
            lastFinger2 = finger;
        } else {
            return;
        }
        if (lastFinger == null)
            return;

        callback.accept(twoFingerVerticalScroll(Gesture.Stage.RUNNING, lastFinger, finger));
        callback.accept(twoFingerHorizontalScroll(Gesture.Stage.RUNNING, lastFinger, finger));
    }

    /**
     * 双指长按（{@code TWO_FINGER_MOVE_DRAG}）：左键按下，光标跟着"在动的那根"走。
     *
     * <p>与单指拖拽的区别只在左键是谁按的：这里左键由**手势**持有，所以
     * <ul>
     * <li>滑动的那根抬起 ⇒ 左键**保持按下**，等它（或另一根）再放上来接着滑，不必重新来一遍；</li>
     * <li>换了一根手指驱动光标 ⇒ 发一次 {@code START} 让控件把参考点重设到新手指的位置，
     * 否则会按"新手指 − 上一根手指"算出一大跳（控件侧看到重复的 START 不会再按一次左键）；</li>
     * <li>所有手指都离开、或被 {@link #reset()} / 第三个手指打断 ⇒ 松开左键。</li>
     * </ul>
     */
    private void processTwoFingerMoveDrag(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Up) {
            fingerCount--;
            if (downFinger1 != null && finger.getId() == downFinger1.getId())
                downFinger1 = lastFinger1 = null;
            else if (downFinger2 != null && finger.getId() == downFinger2.getId())
                downFinger2 = lastFinger2 = null;
            else
                return;

            if (fingerCount <= 0) {
                finishDrag();
                fingerCount = 0;
                clearFingerCache();
                state = State.IDLE;
                return;
            }
            if (finger.getId() == activeFingerId) {
                // 驱动光标的那根走了：换另一根继续拖，并让控件重设参考点
                activeFingerId = remainingFingerId();
                dragRebasePending = true;
            }
            log("长按：一根手指抬起，左键保持按下（还剩 " + fingerCount + " 根）");
            return;
        }

        if (finger.getAction() == Finger.Action.Down) {
            // 抬起后重新放上来的手指（也可能是另一根）：接着滑，不重复按一次左键
            fingerCount++;
            if (downFinger1 == null)
                downFinger1 = lastFinger1 = finger;
            else if (downFinger2 == null)
                downFinger2 = lastFinger2 = finger;
            else {
                fingerCount--;
                return;
            }
            activeFingerId = finger.getId();
            dragRebasePending = true;
            log("长按：手指重新放上来接着滑");
            return;
        }

        if (!isTrackedFinger(finger))
            return;
        updateLastFinger(finger);
        // 不是驱动光标的那根 ⇒ 它的漂移不算数（这就是"容错率"：按住那根抖一抖不影响光标）
        if (finger.getId() != activeFingerId)
            return;

        if (!dragButtonHeld) {
            dragButtonHeld = true;
            dragRebasePending = false;
            emitDrag(Gesture.Stage.START, finger);
            log("长按：按下左键，光标开始跟随");
        } else if (dragRebasePending) {
            dragRebasePending = false;
            emitDrag(Gesture.Stage.START, finger);
        } else {
            emitDrag(Gesture.Stage.RUNNING, finger);
        }
    }

    /**
     * 收尾长按：发出 {@code FINISH} 让控件松开左键。
     *
     * <p>坐标用最后发出去的那个位置（{@link #lastDragX}/{@link #lastDragY}）：此刻手指可能都已经
     * 抬起、拿不到 {@link Finger} 了，而 {@code FINISH} 必须发出去，否则容器里那个左键会一直按着。
     */
    private void finishDrag() {
        dragRebasePending = false;
        if (!dragButtonHeld)
            return;
        dragButtonHeld = false;
        callback.accept(twoFingerDrag(Gesture.Stage.FINISH, lastDragX, lastDragY));
        log("长按：松开左键");
    }

    private void emitDrag(@NonNull Gesture.Stage stage, @NonNull Finger finger) {
        lastDragX = finger.getPoint().x;
        lastDragY = finger.getPoint().y;
        callback.accept(twoFingerDrag(stage, lastDragX, lastDragY));
    }

    /** 取下另一个（还在按着的）槽位上的手指 id，没有则返回 -1。 */
    private int remainingFingerId() {
        for (Finger finger : new Finger[]{downFinger1, downFinger2}) {
            if (finger != null)
                return finger.getId();
        }
        return -1;
    }

    private void processAdditionalFinger() {
        // 第三个手指：这个手势到此为止，先把左键松开，然后忽略到所有手指离开
        if (state == State.TWO_FINGER_MOVE_DRAG)
            finishDrag();
        fingerCount++;
        clearFingerCache();
        state = State.BLOCK;
    }

    private boolean isTrackedFinger(@NonNull Finger finger) {
        return (downFinger1 != null && finger.getId() == downFinger1.getId())
                || (downFinger2 != null && finger.getId() == downFinger2.getId());
    }

    private void updateLastFinger(@NonNull Finger finger) {
        if (downFinger1 != null && finger.getId() == downFinger1.getId())
            lastFinger1 = finger;
        else if (downFinger2 != null && finger.getId() == downFinger2.getId())
            lastFinger2 = finger;
    }

    private double motionOf1() {
        return downFinger1 == null || lastFinger1 == null ? 0 : fingerDistance(lastFinger1, downFinger1);
    }

    private double motionOf2() {
        return downFinger2 == null || lastFinger2 == null ? 0 : fingerDistance(lastFinger2, downFinger2);
    }

    private boolean isTwoFingerTap(long actionTime) {
        if (downFinger1 == null || downFinger2 == null || lastFinger1 == null || lastFinger2 == null)
            return false;
        return Math.abs(downFinger2.getActionTime() - downFinger1.getActionTime()) <=
                DefaultTwoFingerChordTime &&
                actionTime - downFinger1.getActionTime() <= DefaultTwoFingerTapTime &&
                fingerDistance(lastFinger1, downFinger1) <= moveTriggerDistance &&
                fingerDistance(lastFinger2, downFinger2) <= moveTriggerDistance;
    }

    private void clearFingerCache() {
        downFinger1 = null;
        downFinger2 = null;
        lastFinger1 = null;
        lastFinger2 = null;
        releasedFingerId = 0;
        firstReleaseTime = 0;
        // 只对当前这一次双指手势有效的状态，手势一散全部作废
        activeFingerId = -1;
        dragButtonHeld = false;
        dragRebasePending = false;
        pendingFrameTime = -1;
        pendingFrameFingers = 0;
        twoFingerDownTime = 0;
    }

    private void log(@NonNull String message) {
        Consumer<String> sink = logger;
        if (sink != null)
            sink.accept(message);
    }

    @NonNull
    private Gesture oneFingerClick(@NonNull Gesture.Stage stage) {
        return new Gesture(Gesture.Type.ONE_FINGER_CLICK, stage, Gesture.Direction.NONE, 0, 0);
    }

    @NonNull
    private Gesture oneFingerDrag(@NonNull Gesture.Stage stage, @NonNull Finger finger) {
        return new Gesture(Gesture.Type.ONE_FINGER_DRAG, stage, Gesture.Direction.NONE,
                finger.getPoint().x, finger.getPoint().y);
    }

    @NonNull
    private Gesture twoFingerClick(@NonNull Gesture.Stage stage) {
        return new Gesture(Gesture.Type.TWO_FINGERS_CLICK, stage, Gesture.Direction.NONE, 0, 0);
    }

    @NonNull
    private Gesture twoFingerVerticalScroll(@NonNull Gesture.Stage stage, @NonNull Finger lastFinger,
                                            @NonNull Finger finger) {

        return new Gesture(Gesture.Type.TWO_FINGERS_SCROLL, stage, Gesture.Direction.VERTICAL, 0,
                finger.getPoint().y - lastFinger.getPoint().y);
    }

    @NonNull
    private Gesture twoFingerHorizontalScroll(@NonNull Gesture.Stage stage, @NonNull Finger lastFinger,
                                              @NonNull Finger finger) {

        return new Gesture(Gesture.Type.TWO_FINGERS_SCROLL, stage, Gesture.Direction.HORIZONTAL,
                finger.getPoint().x - lastFinger.getPoint().x, 0);
    }

    /**
     * 双指拖拽手势：坐标就是驱动光标那根手指的**绝对**位置。
     *
     * <p>注意这里给的是绝对坐标，控件按"与上一次的差"算相对位移，所以"换了手指"时必须补一个
     * {@code START} 把控件的参考点重设到新手指上，否则那一帧会算出一大跳。
     */
    @NonNull
    private Gesture twoFingerDrag(@NonNull Gesture.Stage stage, float x, float y) {
        return new Gesture(Gesture.Type.TWO_FINGERS_DRAG, stage, Gesture.Direction.NONE, x, y);
    }

    private double fingerDistance(@NonNull Finger finger1, @NonNull Finger finger2) {
        return Math.hypot(finger1.getPoint().x - finger2.getPoint().x,
                finger1.getPoint().y - finger2.getPoint().y);
    }
}
