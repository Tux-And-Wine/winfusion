package com.winfusion.dialog;

import android.app.Dialog;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.core.shm.driver.TaskManagerDriver;
import com.winfusion.databinding.DialogTaskManagerBinding;
import com.winfusion.databinding.ListItemProcessBinding;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

public class TaskManagerDialogFragment extends DialogFragment {

    private static final long REFRESH_MS = 1000L;

    private DialogTaskManagerBinding binding;
    private TaskManagerDriver driver;
    private ProcessAdapter adapter;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshRunnable = this::refreshFromDriver;
    private final TaskManagerDriver.Listener listener = new TaskManagerDriver.Listener() {
        @Override
        public void onProcessList(@NonNull List<TaskManagerDriver.ProcessInfo> processes) {
            if (!isAdded())
                return;
            requireActivity().runOnUiThread(() -> updateList(processes));
        }
    };

    public TaskManagerDialogFragment() {
    }

    public TaskManagerDialogFragment(@Nullable TaskManagerDriver driver) {
        this.driver = driver;
    }

    public void setDriver(@Nullable TaskManagerDriver driver) {
        if (this.driver != null)
            this.driver.removeListener(listener);
        this.driver = driver;
        if (this.driver != null && isAdded()) {
            this.driver.addListener(listener);
            refreshFromDriver();
        }
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setCancelable(true);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogTaskManagerBinding.inflate(getLayoutInflater());
        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.task_manager)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.new_task, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        adapter = new ProcessAdapter(this::confirmEndProcess);
        binding.listProcesses.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.listProcesses.setAdapter(adapter);
        if (driver != null) {
            driver.addListener(listener);
            refreshFromDriver();
        } else {
            binding.textEmpty.setVisibility(View.VISIBLE);
            binding.textEmpty.setText(R.string.task_manager_unavailable);
            binding.listProcesses.setVisibility(View.GONE);
            binding.textProcessCount.setText(getString(R.string.processes) + ": 0");
        }
        return binding.getRoot();
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog instanceof AlertDialog) {
            ((AlertDialog) dialog).getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener(v -> showNewTaskPrompt());
        }
        if (binding != null)
            binding.getRoot().post(this::adjustListHeight);
        handler.post(refreshRunnable);
    }

    /**
     * 横屏时为对话框底部按钮预留空间，避免固定高度的列表被窗口底部裁掉。
     */
    private void adjustListHeight() {
        if (binding == null || !(getDialog() instanceof AlertDialog dialog))
            return;

        View positiveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        View negativeButton = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (positiveButton == null || negativeButton == null)
            return;

        View list = binding.listProcesses;
        int[] listLocation = new int[2];
        int[] positiveLocation = new int[2];
        int[] negativeLocation = new int[2];
        list.getLocationOnScreen(listLocation);
        positiveButton.getLocationOnScreen(positiveLocation);
        negativeButton.getLocationOnScreen(negativeLocation);

        int actionTop = Math.min(positiveLocation[1], negativeLocation[1]);
        if (actionTop <= listLocation[1])
            return;
        Rect visibleFrame = new Rect();
        list.getWindowVisibleDisplayFrame(visibleFrame);
        int visibleBottom = visibleFrame.bottom - dp(56);
        int availableBottom = Math.min(actionTop, visibleBottom);
        int availableHeight = availableBottom - listLocation[1] - dp(8);
        int height = Math.max(dp(96), Math.min(dp(320), availableHeight));

        ViewGroup.LayoutParams params = list.getLayoutParams();
        if (params.height != height) {
            params.height = height;
            list.setLayoutParams(params);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onStop() {
        handler.removeCallbacks(refreshRunnable);
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        if (driver != null)
            driver.removeListener(listener);
        handler.removeCallbacks(refreshRunnable);
        super.onDestroyView();
        binding = null;
        adapter = null;
    }

    private void refreshFromDriver() {
        if (binding == null)
            return;
        if (driver == null) {
            binding.textEmpty.setVisibility(View.VISIBLE);
            binding.textEmpty.setText(R.string.task_manager_unavailable);
            binding.listProcesses.setVisibility(View.GONE);
            binding.textProcessCount.setText(getString(R.string.processes) + ": 0");
        } else {
            updateList(driver.getProcesses());
        }
        handler.postDelayed(refreshRunnable, REFRESH_MS);
    }

    private void updateList(@NonNull List<TaskManagerDriver.ProcessInfo> processes) {
        if (binding == null || adapter == null)
            return;
        List<TaskManagerDriver.ProcessInfo> snapshot = new ArrayList<>(processes);
        adapter.submitList(snapshot);
        binding.textProcessCount.setText(getString(R.string.processes) + ": " + snapshot.size());
        boolean empty = snapshot.isEmpty();
        binding.textEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (empty)
            binding.textEmpty.setText(R.string.task_manager_empty);
        binding.listProcesses.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void confirmEndProcess(@NonNull TaskManagerDriver.ProcessInfo processInfo) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.end_process)
                .setMessage(getString(R.string.end_process_confirm) + "\n" + processInfo.name
                        + " (" + processInfo.pid + ")")
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (driver != null)
                        driver.killProcess(processInfo.pid);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showNewTaskPrompt() {
        if (driver == null)
            return;
        EditText input = new EditText(requireContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint(R.string.new_task_hint);
        input.setText("taskmgr.exe");
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.new_task)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String command = input.getText() == null ? "" : input.getText().toString().trim();
                    if (command.isEmpty() || driver == null)
                        return;
                    String[] parts = command.split("\\s+", 2);
                    driver.exec(parts[0], parts.length > 1 ? parts[1] : "");
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static String formatMemory(long bytes) {
        if (bytes < 1024)
            return bytes + " B";
        double value = bytes;
        String[] units = {"KB", "MB", "GB", "TB"};
        int unit = -1;
        do {
            value /= 1024.0;
            unit++;
        } while (value >= 1024.0 && unit < units.length - 1);
        return String.format(Locale.US, "%.1f %s", value, units[unit]);
    }

    private static class ProcessAdapter
            extends ListAdapter<TaskManagerDriver.ProcessInfo, ProcessAdapter.Holder> {

        private final Consumer<TaskManagerDriver.ProcessInfo> endCallback;

        ProcessAdapter(@NonNull Consumer<TaskManagerDriver.ProcessInfo> endCallback) {
            super(new DiffCallback());
            this.endCallback = endCallback;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ListItemProcessBinding itemBinding = ListItemProcessBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new Holder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            TaskManagerDriver.ProcessInfo info = Objects.requireNonNull(getItem(position));
            String name = info.name;
            if (info.wow64Process)
                name = name + " *32";
            holder.binding.textName.setText(name);
            holder.binding.textDetails.setText(
                    holder.itemView.getContext().getString(R.string.pid) + " " + info.pid
                            + " · " + formatMemory(info.memoryUsage));
            holder.binding.buttonEnd.setOnClickListener(v -> endCallback.accept(info));
        }

        static class Holder extends RecyclerView.ViewHolder {
            final ListItemProcessBinding binding;

            Holder(@NonNull ListItemProcessBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }

        private static class DiffCallback extends DiffUtil.ItemCallback<TaskManagerDriver.ProcessInfo> {
            @Override
            public boolean areItemsTheSame(@NonNull TaskManagerDriver.ProcessInfo oldItem,
                                           @NonNull TaskManagerDriver.ProcessInfo newItem) {
                return oldItem.pid == newItem.pid;
            }

            @Override
            public boolean areContentsTheSame(@NonNull TaskManagerDriver.ProcessInfo oldItem,
                                              @NonNull TaskManagerDriver.ProcessInfo newItem) {
                return oldItem.pid == newItem.pid
                        && oldItem.memoryUsage == newItem.memoryUsage
                        && oldItem.affinityMask == newItem.affinityMask
                        && oldItem.wow64Process == newItem.wow64Process
                        && Objects.equals(oldItem.name, newItem.name);
            }
        }
    }
}
