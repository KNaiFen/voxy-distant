package dev.voxydistant.server;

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
    void formatBytesCoversAllUnits() {
        assertEquals("0 B", ServerStatsFormatter.formatBytes(-5));
        assertEquals("0 B", ServerStatsFormatter.formatBytes(0));
        assertEquals("512 B", ServerStatsFormatter.formatBytes(512));
        assertEquals("1.5 KiB", ServerStatsFormatter.formatBytes(1536));
        assertEquals("12.5 MiB", ServerStatsFormatter.formatBytes(12 * 1048576L + 524288L));
        assertEquals("2.50 GiB", ServerStatsFormatter.formatBytes(2L * 1073741824L + 536870912L));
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
    void importMaintenancePreservesBenchmarkMarkerAndAvoidsDuplicateFinishedLabel() {
        var runningImport = new ServerStatsFormatter.MaintenanceSnapshot(
                "import", "导入", true, false, false,
                4000, 2000, 1200, 300, 2, 1502, 3004,
                8, 8, 64L * 1048576L, 512L * 1048576L,
                15.0, 80.0, 3);
        var runningSnapshot = new ServerStatsFormatter.Snapshot(
                20.0, 12.0, LoadGovernor.State.NORMAL, 1.0, DEFAULT_THROTTLE,
                "独占导入 · 导入", "", 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 4, 0, 0, 2048,
                0, 0.0, 0, 0,
                0, 128L * 1048576L, 0, 64L * 1048576L,
                0, new long[5], new long[4],
                runningImport, List.of());

        String runningText = ServerStatsFormatter.format(runningSnapshot).getString();
        assertTrue(Pattern.compile("维护任务 import[^\\r\\n]+").matcher(runningText).find());
        assertTrue(runningText.contains("> 维护任务 import (导入 · 进行中) 1,502/3,004"));
        assertTrue(runningText.contains("  [████████░░░░░░░░] 50.0%"));
        assertTrue(runningText.contains("  完成 1,200 · 跳过 300 · 失败 2 · 活动 8"));
        assertTrue(runningText.contains("  线程 8 · 内存 64.0 / 512.0 MiB (13%)"));
        assertTrue(runningText.contains("  耗时 15.0s · 速率 80.0 列/秒 · 异常 3"));
        assertLineWidthsFitDefaultChat(runningText);

        var finishedImport = new ServerStatsFormatter.MaintenanceSnapshot(
                "import", "已结束", false, false, false,
                4000, 2000, 2000, 2000, 0, 4000, 4000,
                0, 8, 0, 512L * 1048576L,
                25.0, 80.0, 0);
        var finishedSnapshot = new ServerStatsFormatter.Snapshot(
                20.0, 12.0, LoadGovernor.State.NORMAL, 1.0, DEFAULT_THROTTLE,
                "无远景订阅", "", 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 4, 0, 0, 2048,
                2000, 20.0, 0, 0,
                0, 128L * 1048576L, 0, 64L * 1048576L,
                0, new long[5], new long[4],
                finishedImport, List.of());

        String finishedText = ServerStatsFormatter.format(finishedSnapshot).getString();
        assertTrue(finishedText.contains("> 维护任务 import (已结束) 4,000/4,000"));
        assertFalse(finishedText.contains("已结束 · 已结束"));
        assertLineWidthsFitDefaultChat(finishedText);
    }

    @Test
    void pregenMaintenanceAndDefensiveInputsDoNotThrow() {
        var pregen = new ServerStatsFormatter.MaintenanceSnapshot(
                "pregen", "准备", true, true, true,
                100, 100, 50, 0, 0, 50, 200,
                4, 0, 0, 0, 10.0, 5.0, 0);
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
        assertFalse(text.contains("  线程 "));
        assertLineWidthsFitDefaultChat(text);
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
