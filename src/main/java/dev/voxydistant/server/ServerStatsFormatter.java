package dev.voxydistant.server;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Spark-inspired structured formatting for {@code /voxydistant stats}. */
final class ServerStatsFormatter {
    private static final int MEMORY_BAR_WIDTH = 8;
    private static final int MAINTENANCE_BAR_WIDTH = 16;
    private static final long KIB = 1024L;
    private static final long MIB = 1024L * 1024L;
    private static final long GIB = 1024L * 1024L * 1024L;

    record Snapshot(
            double tps,
            double mspt,
            LoadGovernor.State throttleState,
            double throttleFactor,
            LoadGovernor.Settings throttleSettings,
            String reason,
            String failure,
            int vanillaPending,
            int cacheActive,
            int generationActive,
            int waitingGeneration,
            int backgroundActive,
            int refreshPending,
            int missingPending,
            long dirtyWrites,
            int pendingDirtyColumns,
            int pendingMissingChecks,
            int workerActive,
            int workerThreads,
            int workerQueueSize,
            int workSize,
            int queueLimit,
            long completed,
            double columnsPerSecond,
            long hits,
            long misses,
            long snapshotMemoryBytes,
            long snapshotMemoryLimitBytes,
            long queuedSendBytes,
            long totalSendLimitBytes,
            long sentBytes,
            long[] sentLevels,
            long[] batchFlushes,
            MaintenanceSnapshot maintenance,
            List<PlayerSnapshot> players
    ) {}

    record MaintenanceSnapshot(
            String type,
            String phase,
            boolean running,
            boolean paused,
            boolean scanning,
            boolean inventorying,
            boolean inventoryReady,
            int regionsDone,
            int regionsTotal,
            long scanned,
            long queued,
            long completed,
            long skipped,
            long failed,
            long processed,
            long total,
            long alreadyCovered,
            int active,
            int importThreads,
            long importMemoryBytes,
            long importBudgetBytes,
            double elapsedSeconds,
            double columnsPerSecond,
            double etaSeconds,
            long unreadable
    ) {}

    record PlayerSnapshot(
            String name,
            int active,
            int cacheActive,
            int generating,
            int pending,
            int sendQueue,
            int inflight,
            long queuedBytes,
            long reservedBytes,
            long capacityBytes,
            long sentBytes
    ) {}

    private static final String[] BYTE_UNITS = {"B", "KiB", "MiB", "GiB"};

    static Component notStarted() {
        return Component.empty()
                .append(brandPrefix())
                .append(text("Voxy Distant 服务端未启动", ChatFormatting.RED));
    }

    static Component format(Snapshot s) {
        if (s == null) return notStarted();
        MutableComponent out = Component.empty();
        double tps = finite(s.tps()), mspt = finite(s.mspt()), cps = finite(s.columnsPerSecond());
        String reason = s.reason() == null || s.reason().isEmpty() ? "未知" : s.reason();

        out.append(brandPrefix())
                .append(Component.literal("Voxy Distant ").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD))
                .append(text("服务端状态", ChatFormatting.GRAY));

        // 1. Load & scheduling
        section(out, "负载与调度");
        row(out, "  ")
                .kv("TPS ", String.format(Locale.ROOT, "%.1f", tps), tpsColor(tps, s.throttleSettings()))
                .kv("MSPT ", String.format(Locale.ROOT, "%.1f ms", mspt), msptColor(mspt, s.throttleSettings()))
                .kv("节流 ", throttleComponent(s.throttleState(), s.throttleFactor(), s.throttleSettings()));

        boolean hasDirtyBacklog = s.pendingDirtyColumns() > 0 || s.pendingMissingChecks() > 0;
        var scheduleRow = row(out, "  ")
                .kv("调度 ", reason, reasonColor(reason))
                .kv("原版等待 ", count(s.vanillaPending()), posColor(s.vanillaPending(), ChatFormatting.YELLOW, ChatFormatting.WHITE));
        if (!hasDirtyBacklog) {
            scheduleRow.kv("刷盘 ", withHover(
                    text(count(s.dirtyWrites()), posColor(s.dirtyWrites(), ChatFormatting.YELLOW, ChatFormatting.WHITE)),
                    String.format(Locale.ROOT, "正在写入批次 %s · 待写脏列 %s · 待检新区块 %s",
                            count(s.dirtyWrites()), count(s.pendingDirtyColumns()), count(s.pendingMissingChecks()))));
        } else {
            row(out, "  刷盘 ")
                    .dimKv("进行 ", s.dirtyWrites(), ChatFormatting.YELLOW, ChatFormatting.WHITE)
                    .dimKv("脏列 ", s.pendingDirtyColumns(), ChatFormatting.YELLOW, ChatFormatting.GRAY)
                    .dimKv("缺失检查 ", s.pendingMissingChecks(), ChatFormatting.YELLOW, ChatFormatting.GRAY);
        }

        if (s.failure() != null && !s.failure().isEmpty()) {
            String fullFailure = s.failure().replace('\r', ' ').replace('\n', ' ');
            String displayFailure = truncateForChat(fullFailure, 42);
            MutableComponent failureText = text(displayFailure, ChatFormatting.RED);
            if (!displayFailure.equals(fullFailure)) withHover(failureText, fullFailure);
            newline(out);
            out.append(Component.literal("  异常 ").withStyle(ChatFormatting.RED, ChatFormatting.BOLD)).append(failureText);
        }

        // 2. Cache & generation
        section(out, "缓存与生成");
        long totalLookups = Math.max(0L, s.hits()) + Math.max(0L, s.misses());
        var hitRow = row(out, "  缓存命中 ");
        if (totalLookups == 0) {
            hitRow.append(text("暂无", ChatFormatting.DARK_GRAY)).append(text(" (0 次查询)", ChatFormatting.DARK_GRAY));
        } else {
            double hitRate = 100.0 * Math.max(0L, s.hits()) / totalLookups;
            hitRow.append(text(String.format(Locale.ROOT, "%.1f%%", hitRate), bandDesc(hitRate, 90.0, 60.0)))
                    .append(text(" (", ChatFormatting.DARK_GRAY))
                    .append(text(count(s.hits()), ChatFormatting.WHITE))
                    .append(text(" / ", ChatFormatting.DARK_GRAY))
                    .append(text(count(totalLookups), ChatFormatting.GRAY))
                    .append(text(")", ChatFormatting.DARK_GRAY));
        }

        row(out, "  累计生成 ")
                .append(text(count(s.completed()) + " 列", ChatFormatting.WHITE))
                .append(text(String.format(Locale.ROOT, " (%.2f 列/秒)", cps), ChatFormatting.DARK_GRAY));

        MutableComponent generationActiveText = text(count(s.generationActive()),
                posColor(s.generationActive(), ChatFormatting.YELLOW, ChatFormatting.WHITE));
        if (s.waitingGeneration() > 0) {
            withHover(generationActiveText, "等待生成容量或节流解除的列数：" + count(s.waitingGeneration()));
        }
        row(out, "  并发 ")
                .dimKv("读缓存 ", s.cacheActive(), ChatFormatting.AQUA, ChatFormatting.WHITE)
                .kv("生成 ", ChatFormatting.DARK_GRAY, generationActiveText)
                .dimKv("后台 ", s.backgroundActive(), ChatFormatting.YELLOW, ChatFormatting.WHITE);

        ChatFormatting poolColor = s.workerThreads() > 0 && s.workerActive() >= s.workerThreads()
                ? ChatFormatting.YELLOW : ChatFormatting.WHITE;
        row(out, "  ")
                .kv("工作池 ", s.workerActive() + "/" + s.workerThreads(), poolColor)
                .append(text(" (排队 ", ChatFormatting.DARK_GRAY))
                .append(text(count(s.workerQueueSize()), queueColor(s.workerQueueSize(), s.queueLimit())))
                .append(text(")", ChatFormatting.DARK_GRAY))
                .kv("任务 ", count(s.workSize()), queueColor(s.workSize(), s.queueLimit()))
                .append(text("/" + count(s.queueLimit()), ChatFormatting.DARK_GRAY));

        if (s.refreshPending() > 0 || s.missingPending() > 0) {
            row(out, "  后台队列 ")
                    .dimKv("刷新 ", s.refreshPending(), ChatFormatting.YELLOW, ChatFormatting.GRAY)
                    .dimKv("补生成 ", s.missingPending(), ChatFormatting.YELLOW, ChatFormatting.GRAY);
        }

        // 3. Memory & transfer
        section(out, "内存与传输");
        row(out, "  快照内存 ").append(usageWithBar(s.snapshotMemoryBytes(), s.snapshotMemoryLimitBytes(), MEMORY_BAR_WIDTH));
        row(out, "  发送缓冲 ").append(usageWithBar(s.queuedSendBytes(), s.totalSendLimitBytes(), MEMORY_BAR_WIDTH));

        long[] sentLevels = s.sentLevels() == null ? new long[0] : s.sentLevels();
        List<Integer> nonZeroLevels = new ArrayList<>();
        for (int i = 0; i < sentLevels.length; i++) if (sentLevels[i] > 0) nonZeroLevels.add(i);

        String sentHover = nonZeroLevels.isEmpty()
                ? "累计发送精确字节：" + count(Math.max(0L, s.sentBytes())) + " B（单列分层均为 0 B，合批不拆分归属）"
                : "累计发送精确字节：" + count(Math.max(0L, s.sentBytes())) + " B";
        row(out, "  累计发送 ").append(withHover(text(formatBytes(s.sentBytes()), ChatFormatting.WHITE), sentHover));

        long[] batches = s.batchFlushes();
        String[] batchStr = new String[4];
        int batchChars = 0;
        for (int i = 0; i < 4; i++) {
            batchStr[i] = count(batches != null && batches.length > i ? batches[i] : 0L);
            batchChars += batchStr[i].length();
        }
        var batchRow = row(out, "  合批触发 ")
                .kv("满 ", ChatFormatting.DARK_GRAY, batchStr[0], ChatFormatting.WHITE)
                .kv("预算 ", ChatFormatting.DARK_GRAY, batchStr[1], ChatFormatting.WHITE);
        if (batchChars > 20) batchRow = row(out, "           ");
        batchRow.kv("尾 ", ChatFormatting.DARK_GRAY, batchStr[2], ChatFormatting.WHITE)
                .kv("tick ", ChatFormatting.DARK_GRAY, batchStr[3], ChatFormatting.WHITE);

        if (!nonZeroLevels.isEmpty()) {
            var levelRow = row(out, "  单列分层 ");
            for (int idx = 0; idx < nonZeroLevels.size(); idx++) {
                if (idx == 3) levelRow = row(out, "           ");
                int level = nonZeroLevels.get(idx);
                levelRow.kv("L" + level + " ", ChatFormatting.DARK_GRAY, formatBytes(sentLevels[level]), ChatFormatting.WHITE);
            }
        }

        // 4. Maintenance task
        if (s.maintenance() != null) appendMaintenance(out, s.maintenance());

        // 5. Subscribed players
        List<PlayerSnapshot> players = s.players() == null ? List.of() : s.players();
        newline(out);
        if (players.isEmpty()) {
            out.append(text("> ", ChatFormatting.GOLD))
                    .append(text("订阅玩家", ChatFormatting.WHITE))
                    .append(text(": 暂无", ChatFormatting.DARK_GRAY));
            return out;
        }
        out.append(text("> ", ChatFormatting.GOLD))
                .append(text("订阅玩家 ", ChatFormatting.WHITE))
                .append(text("(" + players.size() + ")", ChatFormatting.DARK_GRAY));
        for (var player : players) {
            MutableComponent activeText = withHover(
                    text(count(player.active()), posColor(player.active(), ChatFormatting.WHITE, ChatFormatting.GRAY)),
                    String.format(Locale.ROOT, "读缓存 %s · 生成中 %s · 发送队列 %s · 在途包 %s",
                            count(player.cacheActive()), count(player.generating()),
                            count(player.sendQueue()), count(player.inflight())));
            row(out, "  ")
                    .append(text(player.name(), ChatFormatting.AQUA))
                    .kv("活跃 ", activeText)
                    .kv("待请求 ", count(player.pending()), posColor(player.pending(), ChatFormatting.YELLOW, ChatFormatting.GRAY));
            row(out, "    ")
                    .kv("已发 ", formatBytes(player.sentBytes()), ChatFormatting.WHITE)
                    .kv("排队 ", formatBytes(player.queuedBytes()), ChatFormatting.WHITE)
                    .kv("预留 ", playerCreditText(player.reservedBytes(), player.capacityBytes()));
        }
        return out;
    }

    private static String importPrefix(boolean missingOnly) {
        return missingOnly ? "Voxy Distant 补缺导入" : "Voxy Distant 导入";
    }

    static String formatImportInventoryProgressLog(boolean missingOnly, int regionsDone, int regionsTotal,
                                                   long discoveredColumns, long alreadyCovered) {
        String base = String.format(Locale.ROOT, "%s清点中：区域 %s/%s · %s %s 列",
                importPrefix(missingOnly), count(regionsDone), count(regionsTotal),
                missingOnly ? "待补缺" : "已发现", count(discoveredColumns));
        return missingOnly ? base + String.format(Locale.ROOT, " · 已有有效 %s 列", count(alreadyCovered)) : base;
    }

    static String formatImportInventoryLog(boolean missingOnly, int regionsTotal, long expectedColumns,
                                           long alreadyCovered, int threads) {
        String prefix = importPrefix(missingOnly) + "清点完成：共 " + count(regionsTotal) + " 个区域文件，";
        String threadSuffix = threads > 0 ? String.format(Locale.ROOT, "（%d 线程）", threads) : "";
        if (missingOnly) {
            if (expectedColumns <= 0) return prefix + "已有有效 LOD " + count(alreadyCovered) + " 列，无需补缺";
            return prefix + String.format(Locale.ROOT, "已有有效 LOD %s 列，待补缺 %s 列%s",
                    count(alreadyCovered), count(expectedColumns), threadSuffix);
        }
        if (expectedColumns <= 0) return prefix + "未发现可导入区块";
        return prefix + String.format(Locale.ROOT, "预计 %s 列待处理%s", count(expectedColumns), threadSuffix);
    }

    static String formatImportProgressLog(boolean missingOnly, long done, long total, int regionsDone, int regionsTotal,
                                          double rateColumnsPerSecond, double etaSeconds, double elapsedSeconds,
                                          long completed, long skipped, long failed) {
        double percent = total <= 0 ? 0.0 : clamp(100.0 * done / total, 0.0, 100.0);
        String etaText = Double.isFinite(etaSeconds) && etaSeconds >= 0.0 ? "剩余约 " + formatDuration(etaSeconds) : "剩余 估算中";
        String regionsText = regionsTotal > 0 ? String.format(Locale.ROOT, " · 区域 %s/%s", count(regionsDone), count(regionsTotal)) : "";
        return String.format(Locale.ROOT,
                "%s进度：%s/%s 列 (%.1f%%)%s · 速率 %.1f 列/秒 · %s · 已耗时 %s · 完成 %s 跳过 %s 失败 %s",
                importPrefix(missingOnly), count(done), count(total), percent, regionsText,
                Math.max(0.0, finite(rateColumnsPerSecond)), etaText, formatElapsed(elapsedSeconds),
                count(completed), count(skipped), count(failed));
    }

    static String formatImportSyncLog(boolean missingOnly, long completed, long skipped, long failed, double elapsedSeconds) {
        return String.format(Locale.ROOT,
                "%s数据已处理完毕（完成 %s，跳过 %s，失败 %s，耗时 %s），正在同步落盘...",
                importPrefix(missingOnly), count(completed), count(skipped), count(failed), formatElapsed(elapsedSeconds));
    }

    private static void appendMaintenance(MutableComponent out, MaintenanceSnapshot task) {
        newline(out);
        String type = task.type() == null ? "task" : task.type();
        boolean isImport = type.equals("import") || type.equals("import missing");
        boolean isMissingImport = type.equals("import missing");
        // Keep "维护任务 <type>" on one line so benchmark scripts matching it continue working.
        out.append(text("> ", ChatFormatting.GOLD))
                .append(text("维护任务 " + type, ChatFormatting.WHITE))
                .append(text(" (", ChatFormatting.DARK_GRAY));

        if (isImport && task.running() && task.inventorying()) {
            double invPercent = task.regionsTotal() <= 0
                    ? 0.0 : clamp(100.0 * task.regionsDone() / task.regionsTotal(), 0.0, 100.0);
            out.append(text(task.paused() ? "清点 · 已暂停" : "清点中",
                            task.paused() ? ChatFormatting.YELLOW : ChatFormatting.AQUA))
                    .append(text(")", ChatFormatting.DARK_GRAY));
            if (task.regionsTotal() > 0) {
                out.append(text(" " + count(task.regionsDone()) + "/" + count(task.regionsTotal()) + " 文件", ChatFormatting.WHITE));
            }
            row(out, "  ")
                    .append(progressBar(invPercent, ChatFormatting.AQUA, MAINTENANCE_BAR_WIDTH))
                    .append(text(String.format(Locale.ROOT, " %.1f%%", invPercent), ChatFormatting.AQUA))
                    .append(dot())
                    .append(text(task.paused() ? "已暂停" : "估算中", task.paused() ? ChatFormatting.YELLOW : ChatFormatting.DARK_GRAY));
            var footer = row(out, "  ");
            if (isMissingImport) {
                footer.kv("待补 ", count(Math.max(0L, task.total())), ChatFormatting.WHITE)
                        .kv("已有 ", count(Math.max(0L, task.alreadyCovered())), ChatFormatting.GREEN);
            } else {
                footer.kv("已发现 ", count(Math.max(0L, task.total())) + " 列", ChatFormatting.WHITE);
            }
            footer.kv("耗时 ", formatElapsed(task.elapsedSeconds()), ChatFormatting.WHITE);
            return;
        }

        boolean failedAbort = !task.running() && task.failed() > 0 && task.completed() == 0
                && (!isImport || !task.inventoryReady());
        String stateText = failedAbort ? "已失败"
                : !task.running() ? "已结束"
                : task.paused() ? "已暂停"
                : (!isImport && task.scanning()) ? "扫描中" : "进行中";
        ChatFormatting stateColor = failedAbort ? ChatFormatting.RED
                : !task.running() ? ChatFormatting.GRAY
                : task.paused() ? ChatFormatting.YELLOW : ChatFormatting.GREEN;
        double percent = task.total() > 0 ? clamp(100.0 * task.processed() / task.total(), 0.0, 100.0)
                : (failedAbort || (isImport && !task.inventoryReady())) ? 0.0
                : (!task.running() || (isImport && "收尾".equals(task.phase()))) ? 100.0 : 0.0;

        if (isImport && task.running() && task.phase() != null
                && !task.phase().isEmpty() && !task.phase().equals(stateText)) {
            out.append(text(task.phase(), ChatFormatting.AQUA)).append(dot());
        }
        out.append(text(stateText, stateColor)).append(text(")", ChatFormatting.DARK_GRAY));
        if (!isImport || task.inventoryReady()) {
            out.append(text(" " + count(task.processed()) + "/" + count(task.total()), ChatFormatting.WHITE));
        }

        ChatFormatting barColor = failedAbort ? ChatFormatting.RED : task.failed() > 0 ? ChatFormatting.YELLOW : ChatFormatting.GREEN;
        String barTooltip = task.alreadyCovered() > 0
                ? String.format(Locale.ROOT, "已有有效 %s · 扫描槽位 %s · 候选入队 %s",
                count(task.alreadyCovered()), count(task.scanned()), count(task.queued()))
                : String.format(Locale.ROOT, "扫描槽位 %s · 候选入队 %s", count(task.scanned()), count(task.queued()));
        var barRow = row(out, "  ")
                .append(withHover(progressBar(percent, barColor, MAINTENANCE_BAR_WIDTH), barTooltip))
                .append(text(String.format(Locale.ROOT, " %.1f%%", percent), barColor));
        if (task.running()) {
            barRow.append(dot());
            if (task.paused()) barRow.append(text("已暂停", ChatFormatting.YELLOW));
            else if (isImport && "收尾".equals(task.phase())) barRow.append(text("同步落盘中", ChatFormatting.AQUA));
            else if (isImport && !task.inventoryReady()) barRow.append(text("准备中", ChatFormatting.GRAY));
            else if (Double.isFinite(task.etaSeconds()) && task.etaSeconds() >= 0.0) {
                barRow.append(text("剩余 ", ChatFormatting.GRAY)).append(text(formatDuration(task.etaSeconds()), ChatFormatting.AQUA));
            } else {
                barRow.append(text("剩余 ", ChatFormatting.GRAY)).append(text("估算中", ChatFormatting.DARK_GRAY));
            }
        }

        if (isImport) {
            var perfRow = row(out, "  ");
            if (task.regionsTotal() > 0) {
                perfRow.kv("区域 ", count(task.regionsDone()) + "/" + count(task.regionsTotal()), ChatFormatting.WHITE);
            }
            perfRow.kv("速率 ", String.format(Locale.ROOT, "%.1f 列/秒", Math.max(0.0, finite(task.columnsPerSecond()))), ChatFormatting.WHITE)
                    .kv("耗时 ", formatElapsed(task.elapsedSeconds()), ChatFormatting.WHITE);
        }

        row(out, "  ")
                .kv("完成 ", count(task.completed()), ChatFormatting.GREEN)
                .kv("跳过 ", count(task.skipped()), ChatFormatting.GRAY)
                .kv("失败 ", count(task.failed()), posColor(task.failed(), ChatFormatting.RED, ChatFormatting.GRAY))
                .kv("活动 ", count(task.active()), posColor(task.active(), ChatFormatting.AQUA, ChatFormatting.GRAY));

        if (isImport) {
            var detailRow = row(out, "  ")
                    .kv("线程 ", count(task.importThreads()), ChatFormatting.WHITE)
                    .kv("内存 ", usageText(task.importMemoryBytes(), task.importBudgetBytes()));
            if (task.unreadable() > 0) detailRow.kv("异常 ", count(task.unreadable()), ChatFormatting.YELLOW);
        }
    }

    private static final class Row {
        private final MutableComponent out;
        private boolean sep;
        private Row(MutableComponent out) { this.out = out; }
        private Row separate() {
            if (sep) out.append(dot());
            sep = true;
            return this;
        }
        Row kv(String label, ChatFormatting labelColor, String value, ChatFormatting valueColor) {
            return kv(label, labelColor, text(value, valueColor));
        }
        Row kv(String label, ChatFormatting labelColor, MutableComponent value) {
            separate();
            out.append(text(label, labelColor)).append(value);
            return this;
        }
        Row kv(String label, String value, ChatFormatting valueColor) {
            return kv(label, ChatFormatting.GRAY, value, valueColor);
        }
        Row kv(String label, MutableComponent value) {
            return kv(label, ChatFormatting.GRAY, value);
        }
        Row dimKv(String label, long value, ChatFormatting activeColor, ChatFormatting idleColor) {
            return kv(label, ChatFormatting.DARK_GRAY, count(value), posColor(value, activeColor, idleColor));
        }
        Row append(Component component) {
            out.append(component);
            sep = true;
            return this;
        }
    }

    private static Row row(MutableComponent out, String prefix) {
        newline(out);
        if (!prefix.isEmpty()) out.append(text(prefix, ChatFormatting.GRAY));
        return new Row(out);
    }

    private static MutableComponent brandPrefix() {
        return Component.empty()
                .append(text("[", ChatFormatting.DARK_GRAY))
                .append(Component.literal("⚡").withStyle(ChatFormatting.YELLOW))
                .append(text("] ", ChatFormatting.DARK_GRAY));
    }

    private static void section(MutableComponent out, String title) {
        newline(out);
        out.append(text("> ", ChatFormatting.GOLD)).append(text(title, ChatFormatting.WHITE));
    }

    private static void newline(MutableComponent out) { out.append(Component.literal("\n")); }
    private static MutableComponent dot() { return text(" · ", ChatFormatting.DARK_GRAY); }
    private static MutableComponent text(String value, ChatFormatting color) { return Component.literal(value).withStyle(color); }
    private static ChatFormatting posColor(long value, ChatFormatting active, ChatFormatting idle) { return value > 0 ? active : idle; }

    private static MutableComponent withHover(MutableComponent component, String tooltip) {
        return component.withStyle(style -> style.withHoverEvent(new HoverEvent(
                HoverEvent.Action.SHOW_TEXT, text(tooltip, ChatFormatting.GRAY))));
    }

    private static MutableComponent throttleComponent(LoadGovernor.State state, double factor, LoadGovernor.Settings settings) {
        String label;
        ChatFormatting color;
        if (settings != null && !settings.enabled()) {
            label = "已关闭";
            color = ChatFormatting.DARK_GRAY;
        } else if (state == null) {
            label = "未知";
            color = ChatFormatting.GRAY;
        } else {
            int pct = (int) Math.round(clamp(finite(factor) * 100.0, 0.0, 100.0));
            switch (state) {
                case NORMAL -> { label = "正常"; color = ChatFormatting.GREEN; }
                case SLOWING -> { label = "减速 " + pct + "%"; color = ChatFormatting.YELLOW; }
                case RECOVERING -> { label = "恢复 " + pct + "%"; color = ChatFormatting.YELLOW; }
                case PAUSED -> { label = "已暂停"; color = ChatFormatting.RED; }
                default -> { label = state.name(); color = ChatFormatting.GRAY; }
            }
        }
        MutableComponent component = text(label, color);
        if (settings != null) {
            String tooltip = settings.enabled()
                    ? String.format(Locale.ROOT, "减速 > %.1f ms · 暂停 > %.1f ms 或 TPS < %.1f · 恢复 < %.1f ms 且 TPS >= %.1f",
                    settings.slowMs(), settings.pauseMs(), settings.pauseTps(), settings.resumeMs(), settings.resumeTps())
                    : "服务端自动节流已在配置中关闭";
            withHover(component, tooltip);
        }
        return component;
    }

    private static MutableComponent usageWithBar(long used, long limit, int barWidth) {
        if (limit <= 0) return text(formatBytes(used), ChatFormatting.WHITE);
        long clampedUsed = Math.max(0L, used);
        ChatFormatting color = usageColor((double) clampedUsed / limit);
        return Component.empty()
                .append(progressBar((double) clampedUsed / limit * 100.0, color, barWidth))
                .append(text(" ", ChatFormatting.DARK_GRAY))
                .append(usageText(clampedUsed, limit));
    }

    private static MutableComponent usageText(long used, long limit) {
        if (limit <= 0) return text(formatBytes(used), ChatFormatting.WHITE);
        long clampedUsed = Math.max(0L, used);
        double ratio = (double) clampedUsed / limit;
        ChatFormatting color = usageColor(ratio);
        String[] pair = formatUsagePair(clampedUsed, limit);
        return Component.empty()
                .append(text(pair[0], color))
                .append(text(" / " + pair[1], ChatFormatting.DARK_GRAY))
                .append(text(" (" + Math.round(ratio * 100.0) + "%)", color));
    }

    private static MutableComponent playerCreditText(long reserved, long capacity) {
        long clamped = Math.max(0L, reserved);
        if (capacity <= 0) return text(formatBytes(clamped), posColor(clamped, ChatFormatting.WHITE, ChatFormatting.GRAY));
        double ratio = (double) clamped / capacity;
        long pct = Math.round(ratio * 100.0);
        return withHover(text(pct + "%", usageColor(ratio)),
                String.format(Locale.ROOT, "接收预留 %s / %s (%d%%)", formatBytes(clamped), formatBytes(capacity), pct));
    }

    private static MutableComponent progressBar(double percent, ChatFormatting fillColor, int width) {
        int filled = (int) Math.round(clamp(percent / 100.0, 0.0, 1.0) * width);
        return Component.empty()
                .append(text("[", ChatFormatting.DARK_GRAY))
                .append(text("█".repeat(filled), fillColor))
                .append(text("░".repeat(width - filled), ChatFormatting.DARK_GRAY))
                .append(text("]", ChatFormatting.DARK_GRAY));
    }

    private static String[] formatUsagePair(long used, long limit) {
        int usedUnit = byteUnit(used);
        if (used > 0 && usedUnit == byteUnit(limit)) {
            return new String[]{formatBytesValue(used, usedUnit), formatBytes(limit)};
        }
        return new String[]{formatBytes(used), formatBytes(limit)};
    }

    private static int byteUnit(long bytes) {
        return bytes < KIB ? 0 : bytes < MIB ? 1 : bytes < GIB ? 2 : 3;
    }

    private static String formatBytesValue(long bytes, int unit) {
        return switch (unit) {
            case 0 -> Long.toString(bytes);
            case 1 -> String.format(Locale.ROOT, "%.1f", bytes / (double) KIB);
            case 2 -> String.format(Locale.ROOT, "%.1f", bytes / (double) MIB);
            default -> String.format(Locale.ROOT, "%.2f", bytes / (double) GIB);
        };
    }

    static String formatDuration(double seconds) {
        if (!Double.isFinite(seconds) || seconds < 0.0) return "估算中";
        if (seconds < 1.0) return "<1s";
        long totalSeconds = Math.round(seconds);
        if (totalSeconds < 60L) return totalSeconds + "s";
        if (totalSeconds < 3600L) return String.format(Locale.ROOT, "%dm %02ds", totalSeconds / 60L, totalSeconds % 60L);
        return String.format(Locale.ROOT, "%dh %02dm", totalSeconds / 3600L, (totalSeconds % 3600L) / 60L);
    }

    static String formatElapsed(double seconds) {
        double value = Math.max(0.0, finite(seconds));
        return value < 60.0 ? String.format(Locale.ROOT, "%.1fs", value) : formatDuration(value);
    }

    static String formatBytes(long bytes) {
        if (bytes <= 0) return "0 B";
        int unit = byteUnit(bytes);
        return formatBytesValue(bytes, unit) + " " + BYTE_UNITS[unit];
    }

    private static String count(long value) { return String.format(Locale.ROOT, "%,d", value); }
    private static double finite(double value) { return Double.isFinite(value) ? value : 0.0; }

    private static ChatFormatting bandDesc(double value, double high, double mid) {
        return value >= high ? ChatFormatting.GREEN : value >= mid ? ChatFormatting.YELLOW : ChatFormatting.RED;
    }

    private static ChatFormatting bandAsc(double value, double low, double mid, ChatFormatting okColor) {
        return value >= mid ? ChatFormatting.RED : value >= low ? ChatFormatting.YELLOW : okColor;
    }

    private static ChatFormatting tpsColor(double tps, LoadGovernor.Settings settings) {
        return bandDesc(tps, settings != null ? settings.resumeTps() : 19.5, settings != null ? settings.pauseTps() : 19.0);
    }

    private static ChatFormatting msptColor(double mspt, LoadGovernor.Settings settings) {
        double good = settings != null ? settings.resumeMs() : 35.0;
        double bad = settings != null ? settings.pauseMs() : 45.0;
        return mspt <= good ? ChatFormatting.GREEN : mspt <= bad ? ChatFormatting.YELLOW : ChatFormatting.RED;
    }

    private static ChatFormatting reasonColor(String reason) {
        if (reason == null) return ChatFormatting.GRAY;
        if (reason.equals("工作中") || reason.equals("无远景订阅")) return ChatFormatting.GREEN;
        if (reason.startsWith("独占导入") || reason.startsWith("独占补缺")) return ChatFormatting.AQUA;
        if (reason.equals("TPS/MSPT 节流") || reason.equals("已禁用")
                || reason.equals("保存积压") || reason.contains("失败")) return ChatFormatting.RED;
        return ChatFormatting.YELLOW;
    }

    private static ChatFormatting usageColor(double ratio) { return bandAsc(ratio, 0.75, 0.90, ChatFormatting.GREEN); }

    private static ChatFormatting queueColor(int size, int limit) {
        ChatFormatting ok = posColor(size, ChatFormatting.WHITE, ChatFormatting.GRAY);
        return limit <= 0 ? ok : bandAsc((double) size / limit, 0.50, 0.85, ok);
    }

    private static String truncateForChat(String value, int maxUnits) {
        int units = 0;
        for (int i = 0; i < value.length(); i++) {
            int step = value.charAt(i) < 128 ? 1 : 2;
            if (units + step > maxUnits) return value.substring(0, Math.max(0, i - 2)) + "...";
            units += step;
        }
        return value;
    }

    private static double clamp(double value, double min, double max) { return Math.max(min, Math.min(max, value)); }
    private ServerStatsFormatter() {}
}
