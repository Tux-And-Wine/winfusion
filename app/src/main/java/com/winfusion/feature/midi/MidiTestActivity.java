package com.winfusion.feature.midi;

import android.content.Context;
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
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.winfusion.R;
import com.winfusion.core.fs.ToolHome;
import com.winfusion.core.soundfont.SoundFontPresets;
import com.winfusion.databinding.ActivityMidiTestBinding;
import com.winfusion.feature.content.model.BaseContentModel;
import com.winfusion.feature.content.model.SoundfontModel;
import com.winfusion.feature.launcher.audio.FluidSynthServer;
import com.winfusion.feature.launcher.audio.PulseAudioServer;
import com.winfusion.feature.manager.Constants;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.setting.key.SettingOptions;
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
 * 音频驱动还可以选（{@link FluidSynthServer.AudioDriver}）：{@code OpenSLES} 直出，
 * 或者走 {@code PulseAudio}。选后者要先单独把守护进程拉起来，它与合成器共用同一个临时 home
 * （{@link ToolHome}）—— libpulse 的认证 cookie 就在那个 home 里，两边不一致会直接连不上；
 * 守护进程自己的输出也并进本页的输出面板，「pulse 为什么没起来」不必去翻 logcat。
 * 走 pulse 时还会多出一个 sink 后端下拉（{@code OpenSLES} / {@code AAudio}），
 * 即容器设置里「PulseAudio 后端」那一项，在这里换等价于换守护进程挂的 sink 模块。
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
    /**
     * 默认增益 1.00（{@code synth.gain} = 1，即界面上显示的 1.00）。
     * <p>
     * 不用 fluidsynth 自带的 0.2：那一档听着就像「没出声」，而这一页存在的意义恰恰是判断
     * 「到底有没有声音」，默认值本身不该成为干扰项。
     * </p>
     */
    private static final int DEFAULT_GAIN_PERCENT = 100;
    /** 弹奏用固定力度：本页不做力度感应，省得把「力度太小」也混进失声原因里。 */
    private static final int NOTE_VELOCITY = 100;

    /**
     * PulseAudio 守护进程挂哪个 sink 模块 —— 即 {@code default.pa} 里那一行
     * {@code load-module module-*-sink}；只在音频驱动选
     * {@link FluidSynthServer.AudioDriver#PulseAudio} 时才有意义。
     * <p>
     * 默认 OpenSLES，与容器设置里同一项（{@code SettingKeys.ContainerAudioBackend}）的默认值一致：
     * 这一页最常见的用法就是复现容器里那条链路，一进来就对上才有比较价值。
     * </p>
     */
    @NonNull
    private SettingOptions.AudioBackend pulseSinkBackend = SettingOptions.AudioBackend.OpenSLES;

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
    /** 当前选中的音频驱动；下一次「启动合成器」生效（换驱动等于换一条输出链路）。 */
    @NonNull
    private FluidSynthServer.AudioDriver audioDriver = FluidSynthServer.AudioDriver.OpenSLES;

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
        setupDropdown(binding.editBackend);
        setupDropdown(binding.editSink);

        binding.editSoundfont.setOnItemClickListener(
                (parent, view, position, id) -> selectSoundfont(position));
        binding.editPreset.setOnItemClickListener(
                (parent, view, position, id) -> selectPreset(position));
        binding.editBackend.setOnItemClickListener((parent, view, position, id) -> {
            FluidSynthServer.AudioDriver[] drivers = FluidSynthServer.AudioDriver.values();
            if (position >= 0 && position < drivers.length)
                selectAudioDriver(drivers[position]);
        });
        binding.editSink.setOnItemClickListener((parent, view, position, id) -> {
            SettingOptions.AudioBackend[] backends = SettingOptions.AudioBackend.values();
            if (position >= 0 && position < backends.length)
                selectPulseSinkBackend(backends[position]);
        });

        renderAudioDrivers();
        renderPulseSinkBackends();
    }

    /**
     * 铺「音频驱动」下拉：条目就是 {@link FluidSynthServer.AudioDriver#values()}，顺序即取值顺序。
     * <p>
     * 合成器已经在跑时按它实际用的驱动回填 —— 这一页会随旋转重建，选中项不能丢，
     * 否则「停止」时就判断不出要不要连带停掉 PulseAudio 守护进程。
     * </p>
     */
    private void renderAudioDrivers() {
        if (binding == null)
            return;

        ArrayList<String> labels = new ArrayList<>();
        for (FluidSynthServer.AudioDriver driver : FluidSynthServer.AudioDriver.values())
            labels.add(audioDriverLabel(driver));
        binding.editBackend.setAdapter(dropdownAdapter(labels));

        FluidSynthServer.AudioDriver running = FluidSynthServer.isRunning()
                ? FluidSynthServer.getCurrentAudioDriver() : null;
        selectAudioDriver(running != null ? running : audioDriver);
    }

    private void selectAudioDriver(@NonNull FluidSynthServer.AudioDriver driver) {
        if (binding == null)
            return;
        audioDriver = driver;
        binding.editBackend.setText(audioDriverLabel(driver), false);
        // sink 后端只有走 pulse 时才存在：直出的时候把整行收起来，不占版面也不误导
        // （藏的是整行而不是输入框：输入框外面那层还带着外边距）
        binding.layoutSinkRow.setVisibility(
                driver == FluidSynthServer.AudioDriver.PulseAudio ? View.VISIBLE : View.GONE);
    }

    /**
     * 铺「PulseAudio 后端」下拉：条目就是 {@link SettingOptions.AudioBackend#values()}，顺序即取值顺序。
     * <p>
     * 就是容器设置里的那一项（{@code SettingKeys.ContainerAudioBackend}），只是搬到调试页上：
     * 排查「容器没声音」时经常要在 sles / aaudio 之间来回换，从页面直接换比去设置页改再重启快得多。
     * 守护进程已经在跑时按它实际挂的那个回填 —— 与「音频驱动」同理，页面重建后选择不能丢：
     * 丢成默认值的话，下一次「停止 → 启动」会换成另一个 sink 而没人察觉。
     * </p>
     */
    private void renderPulseSinkBackends() {
        if (binding == null)
            return;

        ArrayList<String> labels = new ArrayList<>();
        for (SettingOptions.AudioBackend backend : SettingOptions.AudioBackend.values())
            labels.add(audioBackendLabel(backend));
        binding.editSink.setAdapter(dropdownAdapter(labels));

        SettingOptions.AudioBackend running = PulseAudioServer.isRunning()
                ? PulseAudioServer.getCurrentSinkBackend() : null;
        selectPulseSinkBackend(running != null ? running : pulseSinkBackend);
    }

    private void selectPulseSinkBackend(@NonNull SettingOptions.AudioBackend backend) {
        if (binding == null)
            return;
        pulseSinkBackend = backend;
        binding.editSink.setText(audioBackendLabel(backend), false);
    }

    /**
     * 驱动名借用容器设置里既有的那两个字符串，免得同一个东西在设置页和这一页写成两种叫法。
     */
    @NonNull
    private String audioDriverLabel(@NonNull FluidSynthServer.AudioDriver driver) {
        return getString(switch (driver) {
            case OpenSLES -> R.string.opensles;
            case PulseAudio -> R.string.pulseaudio;
        });
    }

    /**
     * sink 后端名同样借用容器设置里那两个字符串（{@code opensles} / {@code aaudio}）。
     * 连标题（{@code R.string.audio_backend}）也是共用的：它和容器里那一项本来就是同一样东西。
     */
    @NonNull
    private String audioBackendLabel(@NonNull SettingOptions.AudioBackend backend) {
        return getString(switch (backend) {
            case AAudio -> R.string.aaudio;
            case OpenSLES -> R.string.opensles;
        });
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
        Context appContext = getApplicationContext();
        FluidSynthServer.AudioDriver driver = audioDriver;
        SettingOptions.AudioBackend sinkBackend = pulseSinkBackend;
        runTask(() -> {
            Path rootfsDir = Rootfs.INSTANCE.getRootfsDir();
            Path homeDir = ToolHome.getDir(appContext);
            // 整轮启动的输出都留在面板里：清空必须放在这里，而不能放进 startWithGain ——
            // 换成 pulse 驱动时守护进程先起，它那几行同样是这一轮的现场，在那边清就被抹掉了
            FluidSynthServer.clearRecentOutput();

            // 失败要说清是「哪一段没起来」：pulse 起不来与合成器起不来，排查方向完全不同
            @StringRes int stage = R.string.midi_test_start_failed;
            try {
                if (driver == FluidSynthServer.AudioDriver.PulseAudio) {
                    stage = R.string.midi_test_pulse_start_failed;
                    startPulse(appContext, rootfsDir, homeDir, sinkBackend);
                }
                stage = R.string.midi_test_start_failed;
                FluidSynthServer.startWithGain(rootfsDir, soundfont, gain(), driver, homeDir);
                return new StartOutcome(0, null);
            } catch (Exception e) {
                Log.e(TAG, "Failed to start the synthesizer with the " + driver.driverName()
                        + " driver.", e);
                // 失败也要收尾：可能已经起来的后端停掉、临时 home 清掉，免得影响下一次
                FluidSynthServer.stop();
                if (driver == FluidSynthServer.AudioDriver.PulseAudio)
                    PulseAudioServer.stop(rootfsDir);
                ToolHome.purge(appContext);
                return new StartOutcome(stage,
                        e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }, outcome -> {
            if (binding == null)
                return;
            setBusy(false);
            if (outcome == null) {
                UiUtils.showShortToast(this, getString(R.string.midi_test_start_failed,
                        getString(R.string.midi_test_start_failed_unknown)));
            } else if (outcome.detail() != null) {
                UiUtils.showShortToast(this, getString(outcome.formatRes(), outcome.detail()));
            } else {
                UiUtils.showShortToast(this, R.string.midi_test_started);
                applyPreset(selectedPreset());
            }
            refreshOutput();
            refreshStatus();
        });
    }

    /**
     * 起 PulseAudio 守护进程 —— 选 pulse 驱动时它是合成器的前置条件。
     * <p>
     * 与容器那份（{@code AudioConfigure}）的差别只在 HOME 与 sink：这里用共享临时 home
     * （{@link ToolHome}），合成器随后也带着同一个 HOME 启动 —— libpulse 的认证 cookie 在
     * {@code $HOME/.config/pulse/cookie}，守护进程与客户端不一致就会直接连不上。
     * sink 由页面上的下拉决定（{@code sles} / {@code aaudio}），改的是 rootfs 里同一份
     * {@code usr/etc/pulse/default.pa}：容器下次启动会按容器自己的设置把它重写一遍，
     * 所以在这里换过之后不用手动还原。
     * 守护进程的输出也并进本页的输出面板，「模块加载失败」这类原因才看得见。
     * </p>
     *
     * @param sinkBackend 守护进程要挂的 sink 模块
     */
    private void startPulse(@NonNull Context context, @NonNull Path rootfsDir,
                            @NonNull Path homeDir,
                            @NonNull SettingOptions.AudioBackend sinkBackend) throws Exception {
        ToolHome.ensure(context);
        PulseAudioServer.start(rootfsDir, sinkBackend, homeDir,
                line -> FluidSynthServer.appendExternalOutput("[pulse] " + line));
    }

    private void stopSynth() {
        setBusy(true);
        Context appContext = getApplicationContext();
        runTask(() -> {
            // 合成器可能已经自己退了（驱动建不出来之类），驱动名照样记着：该收的后端一个不能漏
            FluidSynthServer.AudioDriver driver = FluidSynthServer.getCurrentAudioDriver();
            FluidSynthServer.stop();
            Path rootfsDir = Rootfs.INSTANCE.getRootfsDir();
            if (driver == FluidSynthServer.AudioDriver.PulseAudio)
                PulseAudioServer.stop(rootfsDir);
            // 收尾：临时 home 里可能留着 pulse 的 cookie 与 socket，留着只会干扰下一次
            ToolHome.purge(appContext);
            return null;
        }, ignored -> {
            setBusy(false);
            UiUtils.showShortToast(this, R.string.midi_test_stopped);
            refreshOutput();
        });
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

    /**
     * 启动结果：{@code detail} 为 null 表示成功；失败时用 {@code formatRes} 那条文案
     * 把原因拼出来（合成器起不来 / PulseAudio 起不来）。
     */
    private record StartOutcome(@StringRes int formatRes, @Nullable String detail) {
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
