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

    static Component notStarted() {
        return Component.empty()
                .append(brandPrefix())
                .append(text("Voxy Distant 服务端未启动", ChatFormatting.RED));
    }

    static Component format(Snapshot s) {
        if (s == null) return notStarted();
        MutableComponent out = Component.empty();

        double tps = finite(s.tps());
        double mspt = finite(s.mspt());
        double cps = finite(s.columnsPerSecond());
        String reason = s.reason() == null || s.reason().isEmpty() ? "未知" : s.reason();

        // Header
        out.append(brandPrefix())
                .append(Component.literal("Voxy Distant ").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD))
                .append(text("服务端状态", ChatFormatting.GRAY));

        // 1. Load & scheduling
        newline(out);
        section(out, "负载与调度");

        newline(out);
        out.append(text("  TPS ", ChatFormatting.GRAY))
                .append(text(String.format(Locale.ROOT, "%.1f", tps), tpsColor(tps, s.throttleSettings())))
                .append(dot())
                .append(text("MSPT ", ChatFormatting.GRAY))
                .append(text(String.format(Locale.ROOT, "%.1f ms", mspt), msptColor(mspt, s.throttleSettings())))
                .append(dot())
                .append(text("节流 ", ChatFormatting.GRAY))
                .append(throttleComponent(s.throttleState(), s.throttleFactor(), s.throttleSettings()));

        boolean hasDirtyBacklog = s.pendingDirtyColumns() > 0 || s.pendingMissingChecks() > 0;
        newline(out);
        out.append(text("  调度 ", ChatFormatting.GRAY))
                .append(text(reason, reasonColor(reason)))
                .append(dot())
                .append(text("原版等待 ", ChatFormatting.GRAY))
                .append(text(count(s.vanillaPending()), s.vanillaPending() > 0 ? ChatFormatting.YELLOW : ChatFormatting.WHITE));
        if (!hasDirtyBacklog) {
            out.append(dot())
                    .append(text("刷盘 ", ChatFormatting.GRAY))
                    .append(withHover(
                            text(count(s.dirtyWrites()), s.dirtyWrites() > 0 ? ChatFormatting.YELLOW : ChatFormatting.WHITE),
                            String.format(Locale.ROOT, "正在写入批次 %s · 待写脏列 %s · 待检新区块 %s",
                                    count(s.dirtyWrites()), count(s.pendingDirtyColumns()), count(s.pendingMissingChecks()))));
        } else {
            newline(out);
            out.append(text("  刷盘 ", ChatFormatting.GRAY))
                    .append(text("进行 ", ChatFormatting.DARK_GRAY))
                    .append(text(count(s.dirtyWrites()), s.dirtyWrites() > 0 ? ChatFormatting.YELLOW : ChatFormatting.WHITE))
                    .append(dot())
                    .append(text("脏列 ", ChatFormatting.DARK_GRAY))
                    .append(text(count(s.pendingDirtyColumns()), s.pendingDirtyColumns() > 0 ? ChatFormatting.YELLOW : ChatFormatting.GRAY))
                    .append(dot())
                    .append(text("缺失检查 ", ChatFormatting.DARK_GRAY))
                    .append(text(count(s.pendingMissingChecks()), s.pendingMissingChecks() > 0 ? ChatFormatting.YELLOW : ChatFormatting.GRAY));
        }

        if (s.failure() != null && !s.failure().isEmpty()) {
            newline(out);
            String fullFailure = s.failure().replace('\r', ' ').replace('\n', ' ');
            String displayFailure = truncateForChat(fullFailure, 42);
            MutableComponent failureText = text(displayFailure, ChatFormatting.RED);
            if (!displayFailure.equals(fullFailure)) {
                withHover(failureText, fullFailure);
            }
            out.append(Component.literal("  异常 ").withStyle(ChatFormatting.RED, ChatFormatting.BOLD))
                    .append(failureText);
        }

        // 2. Cache & generation
        newline(out);
        section(out, "缓存与生成");

        long totalLookups = Math.max(0L, s.hits()) + Math.max(0L, s.misses());
        newline(out);
        out.append(text("  缓存命中 ", ChatFormatting.GRAY));
        if (totalLookups == 0) {
            out.append(text("暂无", ChatFormatting.DARK_GRAY))
                    .append(text(" (0 次查询)", ChatFormatting.DARK_GRAY));
        } else {
            double hitRate = 100.0 * Math.max(0L, s.hits()) / totalLookups;
            out.append(text(String.format(Locale.ROOT, "%.1f%%", hitRate), hitRateColor(hitRate)))
                    .append(text(" (", ChatFormatting.DARK_GRAY))
                    .append(text(count(s.hits()), ChatFormatting.WHITE))
                    .append(text(" / ", ChatFormatting.DARK_GRAY))
                    .append(text(count(totalLookups), ChatFormatting.GRAY))
                    .append(text(")", ChatFormatting.DARK_GRAY));
        }

        newline(out);
        out.append(text("  累计生成 ", ChatFormatting.GRAY))
                .append(text(count(s.completed()) + " 列", ChatFormatting.WHITE))
                .append(text(String.format(Locale.ROOT, " (%.2f 列/秒)", cps), ChatFormatting.DARK_GRAY));

        newline(out);
        MutableComponent generationActiveText = text(count(s.generationActive()),
                s.generationActive() > 0 ? ChatFormatting.YELLOW : ChatFormatting.WHITE);
        if (s.waitingGeneration() > 0) {
            withHover(generationActiveText, "等待生成容量或节流解除的列数：" + count(s.waitingGeneration()));
        }
        out.append(text("  并发 ", ChatFormatting.GRAY))
                .append(text("读缓存 ", ChatFormatting.DARK_GRAY))
                .append(text(count(s.cacheActive()), s.cacheActive() > 0 ? ChatFormatting.AQUA : ChatFormatting.WHITE))
                .append(dot())
                .append(text("生成 ", ChatFormatting.DARK_GRAY))
                .append(generationActiveText)
                .append(dot())
                .append(text("后台 ", ChatFormatting.DARK_GRAY))
                .append(text(count(s.backgroundActive()), s.backgroundActive() > 0 ? ChatFormatting.YELLOW : ChatFormatting.WHITE));

        newline(out);
        ChatFormatting poolColor = s.workerThreads() > 0 && s.workerActive() >= s.workerThreads()
                ? ChatFormatting.YELLOW : ChatFormatting.WHITE;
        out.append(text("  工作池 ", ChatFormatting.GRAY))
                .append(text(s.workerActive() + "/" + s.workerThreads(), poolColor))
                .append(text(" (排队 ", ChatFormatting.DARK_GRAY))
                .append(text(count(s.workerQueueSize()), queueColor(s.workerQueueSize(), s.queueLimit())))
                .append(text(")", ChatFormatting.DARK_GRAY))
                .append(dot())
                .append(text("任务 ", ChatFormatting.GRAY))
                .append(text(count(s.workSize()), queueColor(s.workSize(), s.queueLimit())))
                .append(text("/" + count(s.queueLimit()), ChatFormatting.DARK_GRAY));

        if (s.refreshPending() > 0 || s.missingPending() > 0) {
            newline(out);
            out.append(text("  后台队列 ", ChatFormatting.GRAY))
                    .append(text("刷新 ", ChatFormatting.DARK_GRAY))
                    .append(text(count(s.refreshPending()), s.refreshPending() > 0 ? ChatFormatting.YELLOW : ChatFormatting.GRAY))
                    .append(dot())
                    .append(text("补生成 ", ChatFormatting.DARK_GRAY))
                    .append(text(count(s.missingPending()), s.missingPending() > 0 ? ChatFormatting.YELLOW : ChatFormatting.GRAY));
        }

        // 3. Memory & transfer
        newline(out);
        section(out, "内存与传输");

        newline(out);
        out.append(text("  快照内存 ", ChatFormatting.GRAY))
                .append(usageWithBar(s.snapshotMemoryBytes(), s.snapshotMemoryLimitBytes(), MEMORY_BAR_WIDTH));

        newline(out);
        out.append(text("  发送缓冲 ", ChatFormatting.GRAY))
                .append(usageWithBar(s.queuedSendBytes(), s.totalSendLimitBytes(), MEMORY_BAR_WIDTH));

        long[] sentLevels = s.sentLevels() == null ? new long[0] : s.sentLevels();
        List<int[]> nonZeroLevels = new ArrayList<>();
        for (int i = 0; i < sentLevels.length; i++) {
            if (sentLevels[i] > 0) nonZeroLevels.add(new int[]{i});
        }

        newline(out);
        String sentHover = nonZeroLevels.isEmpty()
                ? "累计发送精确字节：" + count(Math.max(0L, s.sentBytes())) + " B（单列分层均为 0 B，合批不拆分归属）"
                : "累计发送精确字节：" + count(Math.max(0L, s.sentBytes())) + " B";
        out.append(text("  累计发送 ", ChatFormatting.GRAY))
                .append(withHover(text(formatBytes(s.sentBytes()), ChatFormatting.WHITE), sentHover));

        long[] batches = s.batchFlushes();
        long fullBatches = batches != null && batches.length > 0 ? batches[0] : 0;
        long budgetBatches = batches != null && batches.length > 1 ? batches[1] : 0;
        long tailBatches = batches != null && batches.length > 2 ? batches[2] : 0;
        long tickBatches = batches != null && batches.length > 3 ? batches[3] : 0;
        String fullStr = count(fullBatches);
        String budgetStr = count(budgetBatches);
        String tailStr = count(tailBatches);
        String tickStr = count(tickBatches);
        boolean wrapBatches = fullStr.length() + budgetStr.length() + tailStr.length() + tickStr.length() > 20;
        newline(out);
        out.append(text("  合批触发 ", ChatFormatting.GRAY))
                .append(text("满 ", ChatFormatting.DARK_GRAY)).append(text(fullStr, ChatFormatting.WHITE))
                .append(dot())
                .append(text("预算 ", ChatFormatting.DARK_GRAY)).append(text(budgetStr, ChatFormatting.WHITE));
        if (wrapBatches) {
            newline(out);
            out.append(text("           ", ChatFormatting.GRAY));
        } else {
            out.append(dot());
        }
        out.append(text("尾 ", ChatFormatting.DARK_GRAY)).append(text(tailStr, ChatFormatting.WHITE))
                .append(dot())
                .append(text("tick ", ChatFormatting.DARK_GRAY)).append(text(tickStr, ChatFormatting.WHITE));

        if (!nonZeroLevels.isEmpty()) {
            newline(out);
            out.append(text("  单列分层 ", ChatFormatting.GRAY));
            for (int idx = 0; idx < nonZeroLevels.size(); idx++) {
                if (idx == 3) {
                    newline(out);
                    out.append(text("           ", ChatFormatting.GRAY));
                } else if (idx > 0) {
                    out.append(dot());
                }
                int level = nonZeroLevels.get(idx)[0];
                out.append(text("L" + level + " ", ChatFormatting.DARK_GRAY))
                        .append(text(formatBytes(sentLevels[level]), ChatFormatting.WHITE));
            }
        }

        // 4. Maintenance task (only if active or finished previously)
        if (s.maintenance() != null) {
            appendMaintenance(out, s.maintenance());
        }

        // 5. Subscribed players
        List<PlayerSnapshot> players = s.players() == null ? List.of() : s.players();
        newline(out);
        if (players.isEmpty()) {
            out.append(text("> ", ChatFormatting.GOLD))
                    .append(text("订阅玩家", ChatFormatting.WHITE))
                    .append(text(": 暂无", ChatFormatting.DARK_GRAY));
        } else {
            out.append(text("> ", ChatFormatting.GOLD))
                    .append(text("订阅玩家 ", ChatFormatting.WHITE))
                    .append(text("(" + players.size() + ")", ChatFormatting.DARK_GRAY));
            for (var player : players) {
                newline(out);
                MutableComponent activeText = withHover(
                        text(count(player.active()), player.active() > 0 ? ChatFormatting.WHITE : ChatFormatting.GRAY),
                        String.format(Locale.ROOT, "读缓存 %s · 生成中 %s · 发送队列 %s · 在途包 %s",
                                count(player.cacheActive()), count(player.generating()),
                                count(player.sendQueue()), count(player.inflight())));
                out.append(text("  " + player.name(), ChatFormatting.AQUA))
                        .append(dot())
                        .append(text("活跃 ", ChatFormatting.GRAY))
                        .append(activeText)
                        .append(dot())
                        .append(text("待请求 ", ChatFormatting.GRAY))
                        .append(text(count(player.pending()), player.pending() > 0 ? ChatFormatting.YELLOW : ChatFormatting.GRAY));

                newline(out);
                out.append(text("    已发 ", ChatFormatting.GRAY))
                        .append(text(formatBytes(player.sentBytes()), ChatFormatting.WHITE))
                        .append(dot())
                        .append(text("排队 ", ChatFormatting.GRAY))
                        .append(text(formatBytes(player.queuedBytes()), ChatFormatting.WHITE))
                        .append(dot())
                        .append(text("预留 ", ChatFormatting.GRAY))
                        .append(playerCreditText(player.reservedBytes(), player.capacityBytes()));
            }
        }

        return out;
    }

    static String formatImportInventoryProgressLog(boolean missingOnly, int regionsDone, int regionsTotal,
                                                   long discoveredColumns, long alreadyCovered) {
        if (missingOnly) {
            return String.format(Locale.ROOT,
                    "Voxy Distant 补缺导入清点中：区域 %s/%s · 待补缺 %s 列 · 已有有效 %s 列",
                    count(regionsDone), count(regionsTotal), count(discoveredColumns), count(alreadyCovered));
        }
        return String.format(Locale.ROOT,
                "Voxy Distant 导入清点中：区域 %s/%s · 已发现 %s 列",
                count(regionsDone), count(regionsTotal), count(discoveredColumns));
    }

    static String formatImportInventoryLog(boolean missingOnly, int regionsTotal, long expectedColumns,
                                           long alreadyCovered, int threads) {
        if (missingOnly) {
            if (expectedColumns <= 0) {
                return String.format(Locale.ROOT,
                        "Voxy Distant 补缺导入清点完成：共 %s 个区域文件，已有有效 LOD %s 列，无需补缺",
                        count(regionsTotal), count(alreadyCovered));
            }
            if (threads > 0) {
                return String.format(Locale.ROOT,
                        "Voxy Distant 补缺导入清点完成：共 %s 个区域文件，已有有效 LOD %s 列，待补缺 %s 列（%d 线程）",
                        count(regionsTotal), count(alreadyCovered), count(expectedColumns), threads);
            }
            return String.format(Locale.ROOT,
                    "Voxy Distant 补缺导入清点完成：共 %s 个区域文件，已有有效 LOD %s 列，待补缺 %s 列",
                    count(regionsTotal), count(alreadyCovered), count(expectedColumns));
        }
        if (expectedColumns <= 0) {
            return String.format(Locale.ROOT,
                    "Voxy Distant 导入清点完成：共 %s 个区域文件，未发现可导入区块",
                    count(regionsTotal));
        }
        if (threads > 0) {
            return String.format(Locale.ROOT,
                    "Voxy Distant 导入清点完成：共 %s 个区域文件，预计 %s 列待处理（%d 线程）",
                    count(regionsTotal), count(expectedColumns), threads);
        }
        return String.format(Locale.ROOT,
                "Voxy Distant 导入清点完成：共 %s 个区域文件，预计 %s 列待处理",
                count(regionsTotal), count(expectedColumns));
    }

    static String formatImportProgressLog(boolean missingOnly, long done, long total, int regionsDone, int regionsTotal,
                                          double rateColumnsPerSecond, double etaSeconds, double elapsedSeconds,
                                          long completed, long skipped, long failed) {
        double percent = total <= 0 ? 0.0 : clamp(100.0 * done / total, 0.0, 100.0);
        String etaText = Double.isFinite(etaSeconds) && etaSeconds >= 0.0
                ? "剩余约 " + formatDuration(etaSeconds)
                : "剩余 估算中";
        StringBuilder out = new StringBuilder();
        out.append(String.format(Locale.ROOT,
                "%s%s/%s 列 (%.1f%%)",
                missingOnly ? "Voxy Distant 补缺导入进度：" : "Voxy Distant 导入进度：",
                count(done), count(total), percent));
        if (regionsTotal > 0) {
            out.append(String.format(Locale.ROOT, " · 区域 %s/%s", count(regionsDone), count(regionsTotal)));
        }
        out.append(String.format(Locale.ROOT,
                " · 速率 %.1f 列/秒 · %s · 已耗时 %s · 完成 %s 跳过 %s 失败 %s",
                Math.max(0.0, finite(rateColumnsPerSecond)),
                etaText,
                formatElapsed(elapsedSeconds),
                count(completed), count(skipped), count(failed)));
        return out.toString();
    }

    static String formatImportSyncLog(boolean missingOnly, long completed, long skipped, long failed, double elapsedSeconds) {
        return String.format(Locale.ROOT,
                "%s（完成 %s，跳过 %s，失败 %s，耗时 %s），正在同步落盘...",
                missingOnly ? "Voxy Distant 补缺导入数据已处理完毕" : "Voxy Distant 导入数据已处理完毕",
                count(completed), count(skipped), count(failed), formatElapsed(elapsedSeconds));
    }

    private static void appendMaintenance(MutableComponent out, MaintenanceSnapshot task) {
        newline(out);
        String type = task.type() == null ? "task" : task.type();
        boolean isImport = type.equals("import") || type.equals("import missing");
        boolean isMissingImport = type.equals("import missing");
        if (isImport && task.running() && task.inventorying()) {
            double invPercent = task.regionsTotal() <= 0
                    ? 0.0
                    : clamp(100.0 * task.regionsDone() / task.regionsTotal(), 0.0, 100.0);
            out.append(text("> ", ChatFormatting.GOLD))
                    .append(text("维护任务 " + type, ChatFormatting.WHITE))
                    .append(text(" (", ChatFormatting.DARK_GRAY))
                    .append(text(task.paused() ? "清点 · 已暂停" : "清点中",
                            task.paused() ? ChatFormatting.YELLOW : ChatFormatting.AQUA))
                    .append(text(")", ChatFormatting.DARK_GRAY));
            if (task.regionsTotal() > 0) {
                out.append(text(" " + count(task.regionsDone()) + "/" + count(task.regionsTotal()) + " 文件", ChatFormatting.WHITE));
            }

            newline(out);
            out.append(text("  ", ChatFormatting.GRAY))
                    .append(progressBar(invPercent, ChatFormatting.AQUA, MAINTENANCE_BAR_WIDTH))
                    .append(text(String.format(Locale.ROOT, " %.1f%%", invPercent), ChatFormatting.AQUA))
                    .append(dot())
                    .append(text(task.paused() ? "已暂停" : "估算中", task.paused() ? ChatFormatting.YELLOW : ChatFormatting.DARK_GRAY));

            newline(out);
            if (isMissingImport) {
                out.append(text("  待补 ", ChatFormatting.GRAY))
                        .append(text(count(Math.max(0L, task.total())), ChatFormatting.WHITE))
                        .append(dot())
                        .append(text("已有 ", ChatFormatting.GRAY))
                        .append(text(count(Math.max(0L, task.alreadyCovered())), ChatFormatting.GREEN))
                        .append(dot())
                        .append(text("耗时 ", ChatFormatting.GRAY))
                        .append(text(formatElapsed(task.elapsedSeconds()), ChatFormatting.WHITE));
            } else {
                out.append(text("  已发现 ", ChatFormatting.GRAY))
                        .append(text(count(Math.max(0L, task.total())) + " 列", ChatFormatting.WHITE))
                        .append(dot())
                        .append(text("耗时 ", ChatFormatting.GRAY))
                        .append(text(formatElapsed(task.elapsedSeconds()), ChatFormatting.WHITE));
            }
            return;
        }

        boolean failedAbort = !task.running() && task.failed() > 0 && task.completed() == 0
                && (!isImport || !task.inventoryReady());
        String stateText = failedAbort ? "已失败"
                : !task.running() ? "已结束"
                : task.paused() ? "已暂停"
                : (!isImport && task.scanning()) ? "扫描中"
                : "进行中";
        ChatFormatting stateColor = failedAbort ? ChatFormatting.RED
                : !task.running() ? ChatFormatting.GRAY
                : task.paused() ? ChatFormatting.YELLOW : ChatFormatting.GREEN;
        double percent;
        if (task.total() > 0) {
            percent = clamp(100.0 * task.processed() / task.total(), 0.0, 100.0);
        } else if (failedAbort || (isImport && !task.inventoryReady())) {
            percent = 0.0;
        } else if (!task.running() || (isImport && "收尾".equals(task.phase()))) {
            percent = 100.0;
        } else {
            percent = 0.0;
        }

        // Keep "维护任务 <type>" on one line so benchmark scripts matching it continue working.
        out.append(text("> ", ChatFormatting.GOLD))
                .append(text("维护任务 " + type, ChatFormatting.WHITE))
                .append(text(" (", ChatFormatting.DARK_GRAY));
        if (isImport && task.running() && task.phase() != null
                && !task.phase().isEmpty() && !task.phase().equals(stateText)) {
            out.append(text(task.phase(), ChatFormatting.AQUA)).append(dot());
        }
        out.append(text(stateText, stateColor))
                .append(text(")", ChatFormatting.DARK_GRAY));
        if (!isImport || task.inventoryReady()) {
            out.append(text(" " + count(task.processed()) + "/" + count(task.total()), ChatFormatting.WHITE));
        }

        newline(out);
        ChatFormatting barColor = failedAbort ? ChatFormatting.RED
                : task.failed() > 0 ? ChatFormatting.YELLOW : ChatFormatting.GREEN;
        String barTooltip = task.alreadyCovered() > 0
                ? String.format(Locale.ROOT, "已有有效 %s · 扫描槽位 %s · 候选入队 %s",
                count(task.alreadyCovered()), count(task.scanned()), count(task.queued()))
                : String.format(Locale.ROOT, "扫描槽位 %s · 候选入队 %s", count(task.scanned()), count(task.queued()));
        MutableComponent bar = withHover(progressBar(percent, barColor, MAINTENANCE_BAR_WIDTH), barTooltip);
        out.append(text("  ", ChatFormatting.GRAY))
                .append(bar)
                .append(text(String.format(Locale.ROOT, " %.1f%%", percent), barColor));
        if (task.running()) {
            out.append(dot());
            if (task.paused()) {
                out.append(text("已暂停", ChatFormatting.YELLOW));
            } else if (isImport && "收尾".equals(task.phase())) {
                out.append(text("同步落盘中", ChatFormatting.AQUA));
            } else if (isImport && !task.inventoryReady()) {
                out.append(text("准备中", ChatFormatting.GRAY));
            } else if (Double.isFinite(task.etaSeconds()) && task.etaSeconds() >= 0.0) {
                out.append(text("剩余 ", ChatFormatting.GRAY))
                        .append(text(formatDuration(task.etaSeconds()), ChatFormatting.AQUA));
            } else {
                out.append(text("剩余 ", ChatFormatting.GRAY))
                        .append(text("估算中", ChatFormatting.DARK_GRAY));
            }
        }

        if (isImport) {
            double cps = Math.max(0.0, finite(task.columnsPerSecond()));
            newline(out);
            out.append(text("  ", ChatFormatting.GRAY));
            if (task.regionsTotal() > 0) {
                out.append(text("区域 ", ChatFormatting.GRAY))
                        .append(text(count(task.regionsDone()) + "/" + count(task.regionsTotal()), ChatFormatting.WHITE))
                        .append(dot());
            }
            out.append(text("速率 ", ChatFormatting.GRAY))
                    .append(text(String.format(Locale.ROOT, "%.1f 列/秒", cps), ChatFormatting.WHITE))
                    .append(dot())
                    .append(text("耗时 ", ChatFormatting.GRAY))
                    .append(text(formatElapsed(task.elapsedSeconds()), ChatFormatting.WHITE));
        }

        newline(out);
        out.append(text("  完成 ", ChatFormatting.GRAY))
                .append(text(count(task.completed()), ChatFormatting.GREEN))
                .append(dot())
                .append(text("跳过 ", ChatFormatting.GRAY))
                .append(text(count(task.skipped()), ChatFormatting.GRAY))
                .append(dot())
                .append(text("失败 ", ChatFormatting.GRAY))
                .append(text(count(task.failed()), task.failed() > 0 ? ChatFormatting.RED : ChatFormatting.GRAY))
                .append(dot())
                .append(text("活动 ", ChatFormatting.GRAY))
                .append(text(count(task.active()), task.active() > 0 ? ChatFormatting.AQUA : ChatFormatting.GRAY));

        if (isImport) {
            newline(out);
            out.append(text("  线程 ", ChatFormatting.GRAY))
                    .append(text(count(task.importThreads()), ChatFormatting.WHITE))
                    .append(dot())
                    .append(text("内存 ", ChatFormatting.GRAY))
                    .append(usageText(task.importMemoryBytes(), task.importBudgetBytes()));
            if (task.unreadable() > 0) {
                out.append(dot())
                        .append(text("异常 ", ChatFormatting.GRAY))
                        .append(text(count(task.unreadable()), ChatFormatting.YELLOW));
            }
        }
    }

    private static MutableComponent brandPrefix() {
        return Component.empty()
                .append(text("[", ChatFormatting.DARK_GRAY))
                .append(Component.literal("⚡").withStyle(ChatFormatting.YELLOW))
                .append(text("] ", ChatFormatting.DARK_GRAY));
    }

    private static void section(MutableComponent out, String title) {
        out.append(text("> ", ChatFormatting.GOLD))
                .append(text(title, ChatFormatting.WHITE));
    }

    private static void newline(MutableComponent out) {
        out.append(Component.literal("\n"));
    }

    private static MutableComponent dot() {
        return text(" · ", ChatFormatting.DARK_GRAY);
    }

    private static MutableComponent text(String value, ChatFormatting color) {
        return Component.literal(value).withStyle(color);
    }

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
        if (limit <= 0) {
            return text(formatBytes(used), ChatFormatting.WHITE);
        }
        long clampedUsed = Math.max(0L, used);
        double ratio = (double) clampedUsed / limit;
        double percent = ratio * 100.0;
        ChatFormatting color = usageColor(ratio);
        return Component.empty()
                .append(progressBar(percent, color, barWidth))
                .append(text(" ", ChatFormatting.DARK_GRAY))
                .append(usageText(clampedUsed, limit));
    }

    private static MutableComponent usageText(long used, long limit) {
        if (limit <= 0) {
            return text(formatBytes(used), ChatFormatting.WHITE);
        }
        long clampedUsed = Math.max(0L, used);
        double ratio = (double) clampedUsed / limit;
        long pct = Math.round(ratio * 100.0);
        ChatFormatting color = usageColor(ratio);
        String[] pair = formatUsagePair(clampedUsed, limit);
        return Component.empty()
                .append(text(pair[0], color))
                .append(text(" / " + pair[1], ChatFormatting.DARK_GRAY))
                .append(text(" (" + pct + "%)", color));
    }

    private static MutableComponent playerCreditText(long reserved, long capacity) {
        long clamped = Math.max(0L, reserved);
        if (capacity <= 0) {
            return text(formatBytes(clamped), clamped > 0 ? ChatFormatting.WHITE : ChatFormatting.GRAY);
        }
        double ratio = (double) clamped / capacity;
        long pct = Math.round(ratio * 100.0);
        ChatFormatting color = usageColor(ratio);
        return withHover(
                text(pct + "%", color),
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
        int limitUnit = byteUnit(limit);
        if (used > 0 && usedUnit == limitUnit) {
            return new String[]{formatBytesValue(used, usedUnit), formatBytes(limit)};
        }
        return new String[]{formatBytes(used), formatBytes(limit)};
    }

    private static int byteUnit(long bytes) {
        if (bytes < KIB) return 0;
        if (bytes < MIB) return 1;
        if (bytes < GIB) return 2;
        return 3;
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
        if (value < 60.0) return String.format(Locale.ROOT, "%.1fs", value);
        return formatDuration(value);
    }

    static String formatBytes(long bytes) {
        if (bytes <= 0) return "0 B";
        if (bytes < KIB) return bytes + " B";
        if (bytes < MIB) return String.format(Locale.ROOT, "%.1f KiB", bytes / (double) KIB);
        if (bytes < GIB) return String.format(Locale.ROOT, "%.1f MiB", bytes / (double) MIB);
        return String.format(Locale.ROOT, "%.2f GiB", bytes / (double) GIB);
    }

    private static String count(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    private static double finite(double value) {
        return Double.isFinite(value) ? value : 0.0;
    }

    private static ChatFormatting tpsColor(double tps, LoadGovernor.Settings settings) {
        double good = settings != null ? settings.resumeTps() : 19.5;
        double bad = settings != null ? settings.pauseTps() : 19.0;
        if (tps >= good) return ChatFormatting.GREEN;
        if (tps >= bad) return ChatFormatting.YELLOW;
        return ChatFormatting.RED;
    }

    private static ChatFormatting msptColor(double mspt, LoadGovernor.Settings settings) {
        double good = settings != null ? settings.resumeMs() : 35.0;
        double bad = settings != null ? settings.pauseMs() : 45.0;
        if (mspt <= good) return ChatFormatting.GREEN;
        if (mspt <= bad) return ChatFormatting.YELLOW;
        return ChatFormatting.RED;
    }

    private static ChatFormatting reasonColor(String reason) {
        if (reason == null) return ChatFormatting.GRAY;
        if (reason.equals("工作中") || reason.equals("无远景订阅")) return ChatFormatting.GREEN;
        if (reason.startsWith("独占导入") || reason.startsWith("独占补缺")) return ChatFormatting.AQUA;
        if (reason.equals("TPS/MSPT 节流") || reason.equals("已禁用")
                || reason.equals("保存积压") || reason.contains("失败")) return ChatFormatting.RED;
        return ChatFormatting.YELLOW;
    }

    private static ChatFormatting hitRateColor(double percent) {
        if (percent >= 90.0) return ChatFormatting.GREEN;
        if (percent >= 60.0) return ChatFormatting.YELLOW;
        return ChatFormatting.RED;
    }

    private static ChatFormatting usageColor(double ratio) {
        if (ratio >= 0.90) return ChatFormatting.RED;
        if (ratio >= 0.75) return ChatFormatting.YELLOW;
        return ChatFormatting.GREEN;
    }

    private static ChatFormatting queueColor(int size, int limit) {
        if (limit <= 0) return size > 0 ? ChatFormatting.WHITE : ChatFormatting.GRAY;
        double ratio = (double) size / limit;
        if (ratio >= 0.85) return ChatFormatting.RED;
        if (ratio >= 0.50) return ChatFormatting.YELLOW;
        return size > 0 ? ChatFormatting.WHITE : ChatFormatting.GRAY;
    }

    private static String truncateForChat(String value, int maxUnits) {
        int units = 0;
        for (int i = 0; i < value.length(); i++) {
            int step = value.charAt(i) < 128 ? 1 : 2;
            if (units + step > maxUnits) {
                return value.substring(0, Math.max(0, i - 2)) + "...";
            }
            units += step;
        }
        return value;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private ServerStatsFormatter() {}
}
