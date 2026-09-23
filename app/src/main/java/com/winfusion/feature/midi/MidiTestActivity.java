package com.winfusion.feature.midi;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.ListAdapter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.winfusion.R;
import com.winfusion.core.soundfont.SoundFontPresets;
import com.winfusion.databinding.ActivityMidiTestBinding;
import com.winfusion.feature.content.model.BaseContentModel;
import com.winfusion.feature.content.model.SoundfontModel;
import com.winfusion.feature.launcher.audio.FluidSynthServer;
import com.winfusion.feature.manager.Constants;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.utils.LifecycleUi;
import com.winfusion.utils.NoFilterArrayAdapter;
import com.winfusion.utils.UiUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * MIDI 测试页：直接拉起 rootfs 里的 FluidSynth，用屏幕上的钢琴弹音听有没有声音。
 * <p>
 * 存在的理由：容器里「MIDI 没声音」这条链上有四五段（游戏 → winmm → midimap →
 * 进程内合成器 → 音频驱动），从末端往前查比从游戏往回查快得多。这一页就是那一端：
 * 它绕开 wine、绕开 midimap，直接用 rootfs 的 fluidsynth 出声 —— 而容器里那份内置合成器
 * dlopen 的正是同一个 libfluidsynth.so，所以「这里能响」等价于「合成器与音频驱动这一端是好的」。
 * </p>
 * <p>
 * 三件事刻意做成可调的，因为它们正是最常见的失声原因：<b>SoundFont</b>（没配或损坏）、
 * <b>乐器</b>（选到空音色）、<b>增益</b>（gain 太小，听着像没声）。合成器的 stdout/stderr
 * 也直接摊在页面上——音频驱动起不来这类错误只会打在那里。
 * </p>
 * <p>
 * 注意：合成器是进程级单例（{@link FluidSynthServer}）。容器运行时，它的合成器和这里的
 * 是同一个进程，所以本页启动/停止都会把容器那个一起动掉。
 * </p>
 */
public class MidiTestActivity extends AppCompatActivity implements PianoKeyboardView.Listener {

    private static final String TAG = "MidiTest";

    /** 输出面板的刷新间隔。合成器输出是低频的，没必要更密。 */
    private static final long OUTPUT_POLL_INTERVAL_MS = 500L;
    /** 「合成器没在跑」的提示节流：连按一排琴键只提示一次。 */
    private static final long NOT_RUNNING_TOAST_INTERVAL_MS = 2000L;

    private static final int DEFAULT_OCTAVES = 2;
    /** 起始音域 C4：中间那个八度，弹什么都好听。 */
    private static final int DEFAULT_BASE_NOTE = 60;
    /** 默认增益 0.20，也就是 fluidsynth 自己的默认值（{@code synth.gain}）。 */
    private static final int DEFAULT_GAIN_PERCENT = 20;
    /** 弹奏用固定力度：本页不做力度感应，省得把「力度太小」也混进失声原因里。 */
    private static final int NOTE_VELOCITY = 100;

    private ActivityMidiTestBinding binding;

    /** 已安装的 soundfont 文件名。 */
    private final ArrayList<String> soundfontNames = new ArrayList<>();
    /** 当前 soundfont 的预置列表（= 界面上的「乐器」）。 */
    private final ArrayList<SoundFontPresets.Preset> presets = new ArrayList<>();

    /** 当前选中的 soundfont 文件名，未选中为 null。 */
    @Nullable
    private String soundfontName;
    private int selectedPresetIndex = -1;
    /** 增益，百分数（10 ~ 200），界面上显示成 0.10 ~ 2.00。 */
    private int gainPercent = DEFAULT_GAIN_PERCENT;

    /** 最近按下的音，仅用于状态行展示。 */
    @Nullable
    private String lastNoteText;
    private long lastNotRunningToast;

    /** 上一次铺到界面上的输出，用来判断要不要重设 TextView（避免每 500ms 重刷滚动位置）。 */
    private int renderedLineCount = -1;
    @Nullable
    private String renderedLastLine;

    private final Handler handler = new Handler(Looper.getMainLooper());

    /** 输出轮询；onStart 起、onStop 停，页面不可见时不做无用功。 */
    private final Runnable outputPoller = new Runnable() {
        @Override
        public void run() {
            refreshOutput();
            handler.postDelayed(this, OUTPUT_POLL_INTERVAL_MS);
        }
    };

    /** 串行后台线程：列 soundfont、解析预置、起进程都不在主线程上做。 */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "midi-test");
        thread.setDaemon(true);
        return thread;
    });

    private final Set<Future<?>> activeTasks = new CopyOnWriteArraySet<>();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMidiTestBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);

        setupAppBar();
        setupDropdowns();
        setupPiano();
        setupControls();
        refreshStatus();
        loadSoundfonts();
    }

    @Override
    protected void onStart() {
        super.onStart();
        // 先摘再挂：onStart/onStop 可能来回多次，重复挂会变成两串轮询
        handler.removeCallbacks(outputPoller);
        handler.post(outputPoller);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(outputPoller);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        for (Future<?> task : activeTasks)
            task.cancel(true);
        activeTasks.clear();
        executor.shutdownNow();
        // 钢琴的 listener 刻意留到最后：view 被 detach 时它会补上按住的音的 noteOff，
        // 清掉 listener 就等于留一串停不下来的音在合成器上
        binding = null;
        super.onDestroy();
    }

    // ------------------------------------------------------------------ 界面

    private void setupAppBar() {
        binding.layoutAppbar.textTitle.setText(R.string.midi_test);
        binding.layoutAppbar.textDescription.setVisibility(View.GONE);
        binding.layoutAppbar.toolbar.setOnClickListener(v ->
                getOnBackPressedDispatcher().onBackPressed());
    }

    private void setupDropdowns() {
        // threshold 0 + 展开动作：点一下就看全部，而不是按输入内容过滤
        setupDropdown(binding.editSoundfont);
        setupDropdown(binding.editPreset);

        binding.editSoundfont.setOnItemClickListener(
                (parent, view, position, id) -> selectSoundfont(position));
        binding.editPreset.setOnItemClickListener(
                (parent, view, position, id) -> selectPreset(position));
    }

    /**
     * 让一个下拉框「点一下看全部」。
     * <p>
     * 聚焦与点击都显式展开：只挂聚焦回调（仓库里另一种用法）在「已有焦点后再点一下」时
     * 展不开，而这里挑乐器是反复操作。
     * </p>
     */
    private void setupDropdown(@NonNull MaterialAutoCompleteTextView edit) {
        edit.setThreshold(0);
        edit.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus)
                showDropdownIfAny(edit);
        });
        edit.setOnClickListener(v -> showDropdownIfAny(edit));
    }

    /**
     * 列表为空时不弹窗：一个没有内容的浮层只会挡住界面，还让人以为点坏了。
     */
    private void showDropdownIfAny(@NonNull MaterialAutoCompleteTextView edit) {
        ListAdapter adapter = edit.getAdapter();
        if (adapter != null && adapter.getCount() > 0)
            edit.showDropDown();
    }

    private void setupPiano() {
        binding.piano.setListener(this);
        binding.piano.setVelocity(NOTE_VELOCITY);
        binding.piano.setBaseNote(DEFAULT_BASE_NOTE);
        binding.piano.setOctaves(DEFAULT_OCTAVES);
        updateOctaveText();
    }

    private void setupControls() {
        binding.buttonStart.setOnClickListener(v -> startSynth());
        binding.buttonStop.setOnClickListener(v -> stopSynth());
        binding.buttonReset.setOnClickListener(v -> resetSynth());

        binding.buttonOctaveDown.setOnClickListener(v -> shiftOctave(-12));
        binding.buttonOctaveUp.setOnClickListener(v -> shiftOctave(12));

        binding.groupOctaves.check(R.id.button_octaves_2);
        binding.groupOctaves.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked)
                return;
            binding.piano.setOctaves(octavesOf(checkedId));
            updateOctaveText();
        });

        binding.sliderGain.setValue(DEFAULT_GAIN_PERCENT);
        binding.textGain.setText(formatGain(gainPercent));
        binding.sliderGain.addOnChangeListener((slider, value, fromUser) -> {
            gainPercent = Math.round(value);
            binding.textGain.setText(formatGain(gainPercent));
            // 运行中直接改，省得为了试音量重启一次合成器
            if (fromUser && FluidSynthServer.isRunning())
                FluidSynthServer.sendCommand("gain " + formatGain(gainPercent));
        });
    }

    private int octavesOf(int checkedId) {
        if (checkedId == R.id.button_octaves_1)
            return 1;
        if (checkedId == R.id.button_octaves_3)
            return 3;
        return 2;
    }

    private void shiftOctave(int delta) {
        binding.piano.setBaseNote(binding.piano.getBaseNote() + delta);
        updateOctaveText();
    }

    private void updateOctaveText() {
        binding.textOctave.setText(binding.piano.describeRange());
    }

    private void setBusy(boolean busy) {
        if (binding == null)
            return;
        binding.buttonStart.setEnabled(!busy);
        binding.buttonStop.setEnabled(!busy);
    }

    // ------------------------------------------------------------------ 数据加载

    /**
     * 列出已安装的 soundfont，默认选内置那个（容器默认用的也是它）。
     */
    private void loadSoundfonts() {
        runTask(() -> {
            ArrayList<String> names = new ArrayList<>();
            for (BaseContentModel model : ContentManager.getInstance().generateInstalledModels()) {
                if (model instanceof SoundfontModel soundfontModel)
                    names.add(soundfontModel.getFileName());
            }
            Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
            return names;
        }, names -> {
            soundfontNames.clear();
            if (names != null)
                soundfontNames.addAll(names);
            renderSoundfonts();
        });
    }

    private void renderSoundfonts() {
        if (binding == null)
            return;
        if (soundfontNames.isEmpty()) {
            // 用空适配器而不是 null：平台里 performFiltering() 是直接 mFilter.filter(...)，
            // 对 null 只靠调用方的判空挡着，没必要依赖那条路径
            binding.editSoundfont.setAdapter(dropdownAdapter(new ArrayList<>()));
            binding.editSoundfont.setText("", false);
            soundfontName = null;
            presets.clear();
            renderPresets();
            return;
        }

        binding.editSoundfont.setAdapter(dropdownAdapter(new ArrayList<>(soundfontNames)));
        int index = soundfontNames.indexOf(Constants.BuiltinSoundfont);
        selectSoundfont(index < 0 ? 0 : index);
    }

    private void selectSoundfont(int index) {
        if (binding == null || index < 0 || index >= soundfontNames.size())
            return;
        soundfontName = soundfontNames.get(index);
        binding.editSoundfont.setText(soundfontName, false);
        loadPresets(soundfontPath(soundfontName));
    }

    /**
     * 读一个 soundfont 里的乐器清单。文件本身可能上百 MB，解析放后台线程。
     */
    private void loadPresets(@Nullable Path file) {
        presets.clear();
        renderPresets();
        if (file == null) {
            Log.w(TAG, "SoundFont is not readable: " + soundfontName);
            return;
        }
        runTask(() -> new ArrayList<>(SoundFontPresets.read(file)), list -> {
            presets.clear();
            if (list != null)
                presets.addAll(list);
            renderPresets();
        });
    }

    private void renderPresets() {
        if (binding == null)
            return;
        if (presets.isEmpty()) {
            // 同上：空适配器而不是 null
            binding.editPreset.setAdapter(dropdownAdapter(new ArrayList<>()));
            binding.editPreset.setText("", false);
            selectedPresetIndex = -1;
            return;
        }

        ArrayList<String> labels = new ArrayList<>(presets.size());
        for (SoundFontPresets.Preset preset : presets)
            labels.add(preset.displayName());
        binding.editPreset.setAdapter(dropdownAdapter(labels));

        // 默认挑 000:000：鼓组之外最容易听出「有没有声音」的就是钢琴
        int index = indexOfPreset(0, 0);
        selectPreset(index < 0 ? 0 : index);
    }

    private int indexOfPreset(int bank, int program) {
        for (int i = 0; i < presets.size(); i++) {
            SoundFontPresets.Preset preset = presets.get(i);
            if (preset.bank() == bank && preset.program() == program)
                return i;
        }
        return -1;
    }

    private void selectPreset(int index) {
        if (binding == null || index < 0 || index >= presets.size())
            return;
        selectedPresetIndex = index;
        SoundFontPresets.Preset preset = presets.get(index);
        binding.editPreset.setText(preset.displayName(), false);
        applyPreset(preset);
    }

    @Nullable
    private SoundFontPresets.Preset selectedPreset() {
        if (selectedPresetIndex < 0 || selectedPresetIndex >= presets.size())
            return null;
        return presets.get(selectedPresetIndex);
    }

    /**
     * 把选中的乐器送给合成器。
     * <p>
     * 用 {@code select}（chan / sfont / bank / prog）而不是 {@code prog}：{@code prog}
     * 只能改音色号、动不了 bank，鼓组（bank 128）就只能靠 {@code select} 选。
     * {@code sfont} 传 0 表示「当前加载的那个字体」——本页只加载一个。
     * </p>
     */
    private void applyPreset(@Nullable SoundFontPresets.Preset preset) {
        if (preset == null || !FluidSynthServer.isRunning())
            return;
        FluidSynthServer.sendCommand(
                "select 0 0 " + preset.bank() + " " + preset.program());
    }

    @Nullable
    private Path soundfontPath(@NonNull String fileName) {
        Path directory = Rootfs.INSTANCE.getFilesDir()
                .resolve(Constants.Contents)
                .resolve(Constants.Soundfont)
                .normalize();
        Path path = directory.resolve(fileName).normalize();
        // 文件名来自界面，与 SoundfontConfigure 一样先挡住目录穿越
        if (!path.startsWith(directory) || !Files.isRegularFile(path) || !Files.isReadable(path))
            return null;
        return path;
    }

    // ------------------------------------------------------------------ 合成器

    private void startSynth() {
        if (soundfontName == null) {
            UiUtils.showShortToast(this, R.string.midi_test_no_soundfont);
            return;
        }
        Path soundfont = soundfontPath(soundfontName);
        if (soundfont == null) {
            UiUtils.showShortToast(this, getString(R.string.midi_test_soundfont_unreadable, soundfontName));
            return;
        }

        setBusy(true);
        runTask(() -> {
            try {
                FluidSynthServer.startWithGain(Rootfs.INSTANCE.getRootfsDir(), soundfont, gain());
                return new StartOutcome(null);
            } catch (Exception e) {
                Log.e(TAG, "Failed to start FluidSynth.", e);
                return new StartOutcome(e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }, outcome -> {
            if (binding == null)
                return;
            setBusy(false);
            String error = outcome == null ? getString(R.string.midi_test_start_failed_unknown)
                    : outcome.error();
            if (error != null) {
                UiUtils.showShortToast(this, getString(R.string.midi_test_start_failed, error));
            } else {
                UiUtils.showShortToast(this, R.string.midi_test_started);
                applyPreset(selectedPreset());
            }
            refreshOutput();
            refreshStatus();
        });
    }

    private void stopSynth() {
        FluidSynthServer.stop();
        UiUtils.showShortToast(this, R.string.midi_test_stopped);
        refreshStatus();
    }

    private void resetSynth() {
        if (!ensureSynthRunning())
            return;
        // reset = 系统复位（所有音关闭 + 控制器复位）。控制器复位会连带把 bank/音色清掉，
        // 所以紧接着要把选中的乐器重新送一遍，否则复位一次就变回默认钢琴
        FluidSynthServer.sendCommand("reset");
        applyPreset(selectedPreset());
        UiUtils.showShortToast(this, R.string.midi_test_reset_sent);
    }

    private boolean ensureSynthRunning() {
        if (FluidSynthServer.isRunning())
            return true;
        long now = SystemClock.elapsedRealtime();
        if (now - lastNotRunningToast > NOT_RUNNING_TOAST_INTERVAL_MS) {
            lastNotRunningToast = now;
            UiUtils.showShortToast(this, R.string.midi_test_not_running);
        }
        return false;
    }

    // ------------------------------------------------------------------ 弹奏

    @Override
    public void onNoteOn(int note, int velocity) {
        if (!ensureSynthRunning())
            return;
        if (!FluidSynthServer.sendCommand("noteon 0 " + note + " " + velocity))
            return;
        lastNoteText = PianoKeyboardView.noteName(note) + " (" + note + ")";
    }

    @Override
    public void onNoteOff(int note) {
        // 页面可能正在退出（合成器也已停），sendCommand 自己会判，不必打扰用户
        FluidSynthServer.sendCommand("noteoff 0 " + note);
    }

    // ------------------------------------------------------------------ 状态与输出

    private float gain() {
        return gainPercent / 100f;
    }

    @NonNull
    private String formatGain(int percent) {
        return String.format(Locale.ROOT, "%.2f", percent / 100f);
    }

    private void refreshStatus() {
        if (binding == null)
            return;
        boolean running = FluidSynthServer.isRunning();
        binding.textStatus.setText(getString(R.string.midi_test_status,
                getString(running ? R.string.midi_test_state_running : R.string.midi_test_state_stopped),
                formatGain(gainPercent),
                lastNoteText == null ? getString(R.string.midi_test_no_note) : lastNoteText));
    }

    /**
     * 把合成器最近的输出铺到面板上，并跟着滚到底。
     * <p>
     * 先比行数与最后一行：内容没变就不动 TextView——否则每次刷新都会把滚动位置拉回底部，
     * 想看前面的报错根本翻不上去。
     * </p>
     */
    private void refreshOutput() {
        if (binding == null)
            return;
        refreshStatus();

        List<String> lines = FluidSynthServer.getRecentOutput();
        String lastLine = lines.isEmpty() ? null : lines.get(lines.size() - 1);
        if (lines.size() == renderedLineCount
                && (lastLine == null ? renderedLastLine == null : lastLine.equals(renderedLastLine)))
            return;

        renderedLineCount = lines.size();
        renderedLastLine = lastLine;
        binding.textOutput.setText(lines.isEmpty()
                ? getString(R.string.midi_test_no_output) : String.join("\n", lines));
        binding.scrollOutput.post(() -> {
            if (binding != null)
                binding.scrollOutput.fullScroll(View.FOCUS_DOWN);
        });
    }

    // ------------------------------------------------------------------ 后台任务

    /** 启动结果：{@code error} 为 null 表示成功。 */
    private record StartOutcome(@Nullable String error) {
    }

    /**
     * 在后台执行任务，完成后切回主线程回调；页面销毁后回调直接丢弃。
     */
    private <T> void runTask(@NonNull Callable<T> task, @NonNull Consumer<T> onResult) {
        FutureTask<Void> future = new FutureTask<>(() -> {
            T value;
            try {
                value = task.call();
            } catch (Throwable t) {
                Log.e(TAG, "Background task failed.", t);
                value = null;
            }
            final T result = value;
            LifecycleUi.post(this, () -> {
                if (binding == null)
                    return;
                onResult.accept(result);
            });
            return null;
        }) {
            @Override
            protected void done() {
                activeTasks.remove(this);
            }
        };
        activeTasks.add(future);
        try {
            executor.execute(future);
        } catch (RejectedExecutionException e) {
            // 页面销毁后线程池已关闭
            activeTasks.remove(future);
            setBusy(false);
        }
    }

    /**
     * 下拉框用的适配器：把所有项原样列出、不按输入过滤。
     * <p>
     * AutoCompleteTextView 默认按输入内容过滤，于是「选中一个之后下拉里就只剩它自己」。
     * 这里要的是「点一下看全部」，所以用仓库里现成的 {@link NoFilterArrayAdapter}。
     * </p>
     */
    @NonNull
    private ArrayAdapter<String> dropdownAdapter(@NonNull List<String> items) {
        return new NoFilterArrayAdapter<>(this, android.R.layout.simple_dropdown_item_1line, items);
    }
}
