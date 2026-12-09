package dev.voxydistant.server;

import dev.voxydistant.pbt.PropertyTestSupport;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class ServerStatsFormatterTest {
    private static final LoadGovernor.Settings DEFAULT_THROTTLE =
            new LoadGovernor.Settings(true, 40.0, 45.0, 35.0, 19.0, 19.5, 20, 20, 3.0, 5.0);

    @BeforeAll
    static void bootstrap() throws Exception {
        //? if >=1.21.1 {
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), java.util.Map.of());
        //?}
        net.minecraft.SharedConstants.tryDetectVersion();
        var boot = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) {
            boot.setBoolean(null, true);
            net.minecraft.core.registries.BuiltInRegistries.bootStrap();
        }
    }

    @Test
    void notStartedMessageHasBrandPrefixAndRedStatus() {
        Component component = ServerStatsFormatter.format(null);
        assertEquals("[⚡] Voxy Distant 服务端未启动", component.getString());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED),
                findStyleColor(component, "Voxy Distant 服务端未启动"));
    }

    @Test
    void formatBytesAndDurationCoverAllUnits() {
        assertEquals("0 B", ServerStatsFormatter.formatBytes(-5));
        assertEquals("0 B", ServerStatsFormatter.formatBytes(0));
        assertEquals("512 B", ServerStatsFormatter.formatBytes(512));
        assertEquals("1.5 KiB", ServerStatsFormatter.formatBytes(1536));
        assertEquals("12.5 MiB", ServerStatsFormatter.formatBytes(12 * 1048576L + 524288L));
        assertEquals("2.50 GiB", ServerStatsFormatter.formatBytes(2L * 1073741824L + 536870912L));

        assertEquals("估算中", ServerStatsFormatter.formatDuration(-1));
        assertEquals("估算中", ServerStatsFormatter.formatDuration(Double.NaN));
        assertEquals("<1s", ServerStatsFormatter.formatDuration(0.4));
        assertEquals("45s", ServerStatsFormatter.formatDuration(45.2));
        assertEquals("1m 00s", ServerStatsFormatter.formatDuration(59.6));
        assertEquals("3m 46s", ServerStatsFormatter.formatDuration(226.0));
        assertEquals("2h 05m", ServerStatsFormatter.formatDuration(7500.0));
        assertEquals("12.3s", ServerStatsFormatter.formatElapsed(12.34));
        assertEquals("1m 06s", ServerStatsFormatter.formatElapsed(66.0));
    }

    @Test
    void idleSnapshotStaysCompactAndClean() {
        var snapshot = new ServerStatsFormatter.Snapshot(
                20.0, 8.4, LoadGovernor.State.NORMAL, 1.0, DEFAULT_THROTTLE,
                "无远景订阅", "", 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 4, 0, 0, 2048,
                0, 0.0, 0, 0,
                0, 128L * 1048576L,
                0, 64L * 1048576L,
                0, new long[5], new long[4],
                null, List.of());

        Component component = ServerStatsFormatter.format(snapshot);
        String text = component.getString();

        assertTrue(text.startsWith("[⚡] Voxy Distant 服务端状态\n"));
        assertTrue(text.contains("> 负载与调度\n  TPS 20.0 · MSPT 8.4 ms · 节流 正常"));
        assertTrue(text.contains("  调度 无远景订阅 · 原版等待 0 · 刷盘 0"));
        assertTrue(text.contains("  缓存命中 暂无 (0 次查询)"));
        assertTrue(text.contains("  快照内存 [░░░░░░░░] 0 B / 128.0 MiB (0%)"));
        assertTrue(text.contains("  发送缓冲 [░░░░░░░░] 0 B / 64.0 MiB (0%)"));
        assertTrue(text.contains("> 订阅玩家: 暂无"));
        assertFalse(text.contains("后台队列"));
        assertFalse(text.contains("单列分层"));
        assertFalse(text.contains("维护任务"));
        assertFalse(text.contains("异常"));

        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GREEN), findStyleColor(component, "20.0"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GREEN), findStyleColor(component, "8.4 ms"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GREEN), findStyleColor(component, "正常"));
        assertNotNull(findHoverText(component, "正常"));
        assertLineWidthsFitDefaultChat(text);
    }

    @Test
    void activeOverloadedSnapshotShowsColorsHoverTooltipsAndBacklog() {
        var players = List.of(
                new ServerStatsFormatter.PlayerSnapshot(
                        "PlayerName123456", 8, 5, 3, 128, 12, 4,
                        2L * 1048576L, 96L * 1048576L, 128L * 1048576L, 123L * 1048576L),
                new ServerStatsFormatter.PlayerSnapshot(
                        "Alex", 0, 0, 0, 0, 0, 0,
                        0, 4096, 0, 512L * 1024L));
        var snapshot = new ServerStatsFormatter.Snapshot(
                17.8, 52.6, LoadGovernor.State.PAUSED, 0.0, DEFAULT_THROTTLE,
                "TPS/MSPT 节流", "IOException: disk full", 14, 4, 6, 12, 2, 18, 512,
                1, 24, 345, 4, 4, 1800, 1200, 2048,
                12345, 42.75, 9500, 500,
                120L * 1048576L, 128L * 1048576L,
                50L * 1048576L, 64L * 1048576L,
                256L * 1048576L,
                new long[]{1048576L, 2L * 1048576L, 3L * 1048576L, 4L * 1048576L, 512L * 1024L},
                new long[]{120, 34, 56, 78},
                null, players);

        Component component = ServerStatsFormatter.format(snapshot);
        String text = component.getString();

        assertTrue(text.contains("  TPS 17.8 · MSPT 52.6 ms · 节流 已暂停"));
        assertTrue(text.contains("  调度 TPS/MSPT 节流 · 原版等待 14"));
        assertTrue(text.contains("  刷盘 进行 1 · 脏列 24 · 缺失检查 345"));
        assertTrue(text.contains("  异常 IOException: disk full"));
        assertTrue(text.contains("  缓存命中 95.0% (9,500 / 10,000)"));
        assertTrue(text.contains("  累计生成 12,345 列 (42.75 列/秒)"));
        assertTrue(text.contains("  并发 读缓存 4 · 生成 6 · 后台 2"));
        assertTrue(text.contains("  工作池 4/4 (排队 1,800) · 任务 1,200/2,048"));
        assertTrue(text.contains("  后台队列 刷新 18 · 补生成 512"));
        assertTrue(text.contains("  快照内存 [████████] 120.0 / 128.0 MiB (94%)"));
        assertTrue(text.contains("  发送缓冲 [██████░░] 50.0 / 64.0 MiB (78%)"));
        assertTrue(text.contains("  合批触发 满 120 · 预算 34 · 尾 56 · tick 78"));
        assertTrue(text.contains("  单列分层 L0 1.0 MiB · L1 2.0 MiB · L2 3.0 MiB\n           L3 4.0 MiB · L4 512.0 KiB"));
        assertTrue(text.contains("> 订阅玩家 (2)"));
        assertTrue(text.contains("  PlayerName123456 · 活跃 8 · 待请求 128"));
        assertTrue(text.contains("    已发 123.0 MiB · 排队 2.0 MiB · 预留 75%"));
        assertTrue(text.contains("    已发 512.0 KiB · 排队 0 B · 预留 4.0 KiB"));

        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), findStyleColor(component, "17.8"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), findStyleColor(component, "52.6 ms"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), findStyleColor(component, "已暂停"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), findStyleColor(component, "TPS/MSPT 节流"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GREEN), findStyleColor(component, "95.0%"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), findStyleColor(component, "120.0"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.YELLOW), findStyleColor(component, "50.0"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.YELLOW), findStyleColor(component, "75%"));

        assertTrue(findHoverText(component, "6").contains("12"));
        assertTrue(findHoverText(component, "256.0 MiB").contains("268,435,456 B"));
        assertTrue(findHoverText(component, "8").contains("读缓存 5 · 生成中 3 · 发送队列 12 · 在途包 4"));
        assertTrue(findHoverText(component, "75%").contains("96.0 MiB / 128.0 MiB"));
        assertLineWidthsFitDefaultChat(text);
    }

    @Test
    void importMaintenanceShowsInventoryEtaSyncAndPeriodicLogFormats() {
        var inventoryingImport = new ServerStatsFormatter.MaintenanceSnapshot(
                "import", "导入", true, false, true,
                true, false, 12, 86,
                0, 0, 0, 0, 0, 0, 8420, 0,
                0, 0, 0, 512L * 1048576L,
                2.1, 0.0, -1.0, 0);
        String invText = ServerStatsFormatter.format(baseSnapshot("独占导入 · 导入", inventoryingImport)).getString();
        assertTrue(Pattern.compile("维护任务 import[^\\r\\n]+").matcher(invText).find());
        assertTrue(invText.contains("> 维护任务 import (清点中) 12/86 文件"));
        assertTrue(invText.contains("  [██░░░░░░░░░░░░░░] 14.0% · 估算中"));
        assertTrue(invText.contains("  已发现 8,420 列 · 耗时 2.1s"));
        assertLineWidthsFitDefaultChat(invText);

        var runningImport = new ServerStatsFormatter.MaintenanceSnapshot(
                "import", "导入", true, false, true,
                false, true, 21, 86,
                25000, 15000, 12300, 45, 2, 12345, 54320, 0,
                8, 8, 64L * 1048576L, 512L * 1048576L,
                66.0, 185.4, 226.0, 3);
        String runningText = ServerStatsFormatter.format(baseSnapshot("独占导入 · 导入", runningImport)).getString();
        assertTrue(Pattern.compile("维护任务 import[^\\r\\n]+").matcher(runningText).find());
        assertTrue(runningText.contains("> 维护任务 import (导入 · 进行中) 12,345/54,320"));
        assertTrue(runningText.contains("  [████░░░░░░░░░░░░] 22.7% · 剩余 3m 46s"));
        assertTrue(runningText.contains("  区域 21/86 · 速率 185.4 列/秒 · 耗时 1m 06s"));
        assertTrue(runningText.contains("  完成 12,300 · 跳过 45 · 失败 2 · 活动 8"));
        assertTrue(runningText.contains("  线程 8 · 内存 64.0 / 512.0 MiB (13%) · 异常 3"));
        assertLineWidthsFitDefaultChat(runningText);

        var missingInventory = new ServerStatsFormatter.MaintenanceSnapshot(
                "import missing", "导入", true, false, true,
                true, false, 12, 86,
                0, 0, 0, 0, 0, 0, 3120, 51200,
                0, 0, 0, 512L * 1048576L,
                2.1, 0.0, -1.0, 0);
        String missingInvText = ServerStatsFormatter.format(baseSnapshot("独占补缺 · 导入", missingInventory)).getString();
        assertTrue(missingInvText.contains("> 维护任务 import missing (清点中) 12/86 文件"));
        assertTrue(missingInvText.contains("  待补 3,120 · 已有 51,200 · 耗时 2.1s"));
        assertLineWidthsFitDefaultChat(missingInvText);

        var runningMissing = new ServerStatsFormatter.MaintenanceSnapshot(
                "import missing", "导入", true, false, true,
                false, true, 54, 86,
                55296, 2000, 1230, 51204, 0, 1234, 3120, 51200,
                8, 8, 64L * 1048576L, 512L * 1048576L,
                6.7, 185.4, 10.2, 0);
        Component missingComp = ServerStatsFormatter.format(baseSnapshot("独占补缺 · 导入", runningMissing));
        String missingText = missingComp.getString();
        assertTrue(missingText.contains("> 维护任务 import missing (导入 · 进行中) 1,234/3,120"));
        assertTrue(missingText.contains("  [██████░░░░░░░░░░] 39.6% · 剩余 10s"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.AQUA), findStyleColor(missingComp, "独占补缺 · 导入"));
        assertLineWidthsFitDefaultChat(missingText);

        var syncingImport = new ServerStatsFormatter.MaintenanceSnapshot(
                "import", "收尾", true, false, false,
                false, true, 86, 86,
                88064, 54320, 54200, 33864, 0, 54320, 54320, 0,
                0, 8, 0, 512L * 1048576L,
                293.0, 185.4, 0.0, 0);
        String syncText = ServerStatsFormatter.format(baseSnapshot("独占导入 · 收尾", syncingImport)).getString();
        assertTrue(syncText.contains("  [████████████████] 100.0% · 同步落盘中"));
        assertLineWidthsFitDefaultChat(syncText);

        var finishedImport = new ServerStatsFormatter.MaintenanceSnapshot(
                "import", "已结束", false, false, false,
                false, true, 86, 86,
                88064, 54320, 54200, 33864, 0, 54320, 54320, 0,
                0, 8, 0, 512L * 1048576L,
                295.0, 183.7, -1.0, 0);
        String finishedText = ServerStatsFormatter.format(baseSnapshot("无远景订阅", finishedImport)).getString();
        assertTrue(finishedText.contains("> 维护任务 import (已结束) 54,320/54,320"));
        assertTrue(finishedText.contains("  [████████████████] 100.0%\n"));
        assertFalse(finishedText.contains("已结束 · 已结束"));
        assertFalse(finishedText.contains("剩余"));
        assertLineWidthsFitDefaultChat(finishedText);

        // Aborted before inventory completes must report failure at 0.0%, not 100.0%.
        var abortedImport = new ServerStatsFormatter.MaintenanceSnapshot(
                "import", "已结束", false, false, false,
                false, false, 0, 0,
                0, 0, 0, 0, 1, 0, 0, 0,
                0, 0, 0, 0,
                1.2, 0.0, -1.0, 0);
        Component abortedComp = ServerStatsFormatter.format(baseSnapshot("导入存储失败，远景服务暂停", abortedImport));
        String abortedText = abortedComp.getString();
        assertTrue(abortedText.contains("> 维护任务 import (已失败)\n"));
        assertTrue(abortedText.contains("  [░░░░░░░░░░░░░░░░] 0.0%\n"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), findStyleColor(abortedComp, "已失败"));
        assertLineWidthsFitDefaultChat(abortedText);

        // Confirmed empty world shows 100.0% while syncing too.
        var emptySyncImport = new ServerStatsFormatter.MaintenanceSnapshot(
                "import missing", "收尾", true, false, false,
                false, true, 10, 10,
                10240, 0, 0, 10240, 0, 0, 0, 5000,
                0, 8, 0, 512L * 1048576L,
                0.8, 0.0, -1.0, 0);
        String emptySyncText = ServerStatsFormatter.format(baseSnapshot("独占补缺 · 收尾", emptySyncImport)).getString();
        assertTrue(emptySyncText.contains("  [████████████████] 100.0% · 同步落盘中"));
        assertLineWidthsFitDefaultChat(emptySyncText);

        assertEquals("Voxy Distant 导入清点中：区域 12/86 · 已发现 8,420 列",
                ServerStatsFormatter.formatImportInventoryProgressLog(false, 12, 86, 8420, 0));
        assertEquals("Voxy Distant 补缺导入清点中：区域 12/86 · 待补缺 3,120 列 · 已有有效 51,200 列",
                ServerStatsFormatter.formatImportInventoryProgressLog(true, 12, 86, 3120, 51200));
        assertEquals("Voxy Distant 导入清点完成：共 86 个区域文件，预计 54,320 列待处理（8 线程）",
                ServerStatsFormatter.formatImportInventoryLog(false, 86, 54320, 0, 8));
        assertEquals("Voxy Distant 导入清点完成：共 0 个区域文件，未发现可导入区块",
                ServerStatsFormatter.formatImportInventoryLog(false, 0, 0, 0, 8));
        assertEquals("Voxy Distant 补缺导入清点完成：共 86 个区域文件，已有有效 LOD 51,200 列，待补缺 3,120 列（8 线程）",
                ServerStatsFormatter.formatImportInventoryLog(true, 86, 3120, 51200, 8));
        assertEquals("Voxy Distant 补缺导入清点完成：共 86 个区域文件，已有有效 LOD 54,320 列，无需补缺",
                ServerStatsFormatter.formatImportInventoryLog(true, 86, 0, 54320, 8));
        assertEquals("Voxy Distant 导入进度：12,345/54,320 列 (22.7%) · 区域 21/86 · 速率 185.4 列/秒 · 剩余约 3m 46s · 已耗时 1m 06s · 完成 12,300 跳过 45 失败 0",
                ServerStatsFormatter.formatImportProgressLog(false, 12345, 54320, 21, 86, 185.4, 226.0, 66.0, 12300, 45, 0));
        assertTrue(ServerStatsFormatter.formatImportProgressLog(true, 10, 3120, 1, 86, 5.0, -1.0, 1.5, 10, 0, 0)
                .startsWith("Voxy Distant 补缺导入进度："));
        assertTrue(ServerStatsFormatter.formatImportProgressLog(true, 10, 3120, 1, 86, 5.0, -1.0, 1.5, 10, 0, 0)
                .contains("剩余 估算中"));
        assertEquals("Voxy Distant 导入数据已处理完毕（完成 54,200，跳过 33,864，失败 0，耗时 4m 53s），正在同步落盘...",
                ServerStatsFormatter.formatImportSyncLog(false, 54200, 33864, 0, 293.0));
        assertEquals("Voxy Distant 补缺导入数据已处理完毕（完成 3,100，跳过 51,220，失败 0，耗时 17.2s），正在同步落盘...",
                ServerStatsFormatter.formatImportSyncLog(true, 3100, 51220, 0, 17.2));
    }

    @Test
    void pregenMaintenanceAndDefensiveInputsDoNotThrow() {
        var pregen = new ServerStatsFormatter.MaintenanceSnapshot(
                "pregen", "准备", true, true, true,
                false, true, 0, 0,
                100, 100, 50, 0, 0, 50, 200, 0,
                4, 0, 0, 0, 10.0, 5.0, 30.0, 0);
        var disabledThrottle = new LoadGovernor.Settings(false, 40, 45, 35, 19, 19.5, 20, 20, 3, 5);
        var snapshot = new ServerStatsFormatter.Snapshot(
                Double.NaN, Double.POSITIVE_INFINITY, null, Double.NaN, disabledThrottle,
                null, null, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0,
                0, Double.NaN, 0, 0,
                200L * 1048576L, 128L * 1048576L,
                -10, 0,
                -5, null, null,
                pregen, null);

        Component component = ServerStatsFormatter.format(snapshot);
        String text = component.getString();
        assertTrue(text.contains("  TPS 0.0 · MSPT 0.0 ms · 节流 已关闭"));
        assertTrue(text.contains("  调度 未知 · 原版等待 0 · 刷盘 0"));
        assertTrue(text.contains("  快照内存 [████████] 200.0 / 128.0 MiB (156%)"));
        assertTrue(text.contains("> 维护任务 pregen (已暂停) 50/200"));
        assertTrue(text.contains("  [████░░░░░░░░░░░░] 25.0% · 已暂停"));
        assertFalse(text.contains("  线程 "));
        assertLineWidthsFitDefaultChat(text);
    }

    @Test
    void longFailureAndMillionScaleBatchesStayWithinChatWidth() {
        String longError = "java.lang.IllegalStateException: LOD invalidation write failed";
        var snapshot = new ServerStatsFormatter.Snapshot(
                20.0, 12.0, LoadGovernor.State.NORMAL, 1.0, DEFAULT_THROTTLE,
                "工作中", longError, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 4, 0, 0, 2048,
                0, 0.0, 0, 0,
                0, 128L * 1048576L, 0, 64L * 1048576L,
                0, new long[5], new long[]{1_000_000, 1_000_000, 1_000_000, 1_000_000},
                null, List.of());

        Component comp = ServerStatsFormatter.format(snapshot);
        String text = comp.getString();
        assertTrue(text.contains("  异常 java.lang.IllegalStateException: LOD inv..."));
        assertEquals(longError, findHoverText(comp, "java.lang.IllegalStateException: LOD inv..."));
        assertTrue(text.contains("  合批触发 满 1,000,000 · 预算 1,000,000\n           尾 1,000,000 · tick 1,000,000"));
        assertLineWidthsFitDefaultChat(text);
    }

    @Test
    void randomizedMaintenanceProgressFormattingClampsExtremeCountersAndRates() {
        PropertyTestSupport.forAll("ServerStatsFormatter_ProgressBoundaries", 250, 0xD295207L, (rng, ignoredTrial) -> {
            long[] counters = {Long.MIN_VALUE, -1, 0, 1, 16, 1_000, Long.MAX_VALUE};
            long done = counters[rng.nextInt(counters.length)], total = counters[rng.nextInt(counters.length)];
            double[] rates = {Double.NaN, Double.NEGATIVE_INFINITY, -1, 0, 1, 1_000_000, Double.POSITIVE_INFINITY, Double.MAX_VALUE};
            double rate = rates[rng.nextInt(rates.length)], eta = rates[rng.nextInt(rates.length)], elapsed = rates[rng.nextInt(rates.length)];
            var task = new ServerStatsFormatter.MaintenanceSnapshot("import", "导入", true, false, true,
                    false, true, rng.nextInt(-1, Integer.MAX_VALUE), rng.nextInt(-1, Integer.MAX_VALUE),
                    done, done, done, done, done, done, total, done,
                    rng.nextInt(-1, Integer.MAX_VALUE), rng.nextInt(-1, Integer.MAX_VALUE), done, total,
                    elapsed, rate, eta, done);
            String formatted = ServerStatsFormatter.format(baseSnapshot("随机维护", task)).getString();
            String log = ServerStatsFormatter.formatImportProgressLog(true, done, total, 0, 0, rate, eta, elapsed, done, done, done);
            assertFalse(formatted.contains("NaN") || formatted.contains("Infinity"), formatted);
            assertFalse(log.contains("NaN") || log.contains("Infinity"), log);
            assertTrue(formatted.contains("%"));
            assertTrue(log.contains("%"));
        });
    }

    private static ServerStatsFormatter.Snapshot baseSnapshot(String reason, ServerStatsFormatter.MaintenanceSnapshot maintenance) {
        return new ServerStatsFormatter.Snapshot(
                20.0, 12.0, LoadGovernor.State.NORMAL, 1.0, DEFAULT_THROTTLE,
                reason, "", 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 4, 0, 0, 2048,
                0, 0.0, 0, 0,
                0, 128L * 1048576L, 0, 64L * 1048576L,
                0, new long[5], new long[4],
                maintenance, List.of());
    }

    private static void assertLineWidthsFitDefaultChat(String text) {
        for (String line : text.split("\n")) {
            int px = estimateMinecraftPixelWidth(line);
            assertTrue(px <= 320, "Line exceeds default 320px Minecraft chat width (" + px + "px): " + line);
        }
    }

    private static int estimateMinecraftPixelWidth(String line) {
        int px = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') px += 4;
            else if (c == '.' || c == ':' || c == ',' || c == '!' || c == '|' || c == '·') px += 3;
            else if (c == '(' || c == ')' || c == '[' || c == ']') px += 4;
            else if (c == '█' || c == '░' || c == '⚡') px += 9;
            else if (c < 128) px += 6;
            else px += 9;
        }
        return px;
    }

    private static TextColor findStyleColor(Component root, String exactText) {
        for (Component part : flatten(root)) {
            if (exactText.equals(part.getString()) && part.getStyle().getColor() != null) {
                return part.getStyle().getColor();
            }
        }
        return null;
    }

    private static String findHoverText(Component root, String exactText) {
        for (Component part : flatten(root)) {
            if (exactText.equals(part.getString())) {
                HoverEvent hover = part.getStyle().getHoverEvent();
                if (hover != null) {
                    Component value = hover.getValue(HoverEvent.Action.SHOW_TEXT);
                    if (value != null) return value.getString();
                }
            }
        }
        return null;
    }

    private static List<Component> flatten(Component component) {
        List<Component> result = new ArrayList<>();
        result.add(component);
        for (Component sibling : component.getSiblings()) {
            result.addAll(flatten(sibling));
        }
        return result;
    }
}
