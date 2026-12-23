package com.enigma.mip.partBC;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class MiPPartBC extends JavaPlugin implements Listener, CommandExecutor {
    private static final int ROUND_SECONDS = 360;
    private static final String MONITOR_TITLE = ChatColor.DARK_AQUA + "应急监控终端";
    private static final String OPERATOR_TITLE = ChatColor.DARK_RED + "应急操作终端";

    private final Map<UUID, Role> playerRoles = new HashMap<>();
    private final Map<UUID, Boolean> pendingInput = new ConcurrentHashMap<>();
    private BukkitTask ticker;
    private BukkitTask liveRefresh;
    private boolean running, failed, success;
    private int remaining = ROUND_SECONDS;

    private boolean ventOpen, depressurized, circulation, circulationStable, supply, supplyDone, isolated;
    private double pressure, concentration;
    private boolean pressureSet, concentrationSet;

    private enum Role { MONITOR, OPERATOR }

    @Override public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("mipbc"), "mipbc command missing from plugin.yml").setExecutor(this);
        loadRoles();
        resetState();
        liveRefresh = Bukkit.getScheduler().runTaskTimer(this, this::refreshOpenViews, 20L, 20L);
        getLogger().info("MiP-PartB-C enabled. Round length: 360 seconds.");
    }

    @Override public void onDisable() {
        if (ticker != null) ticker.cancel();
        if (liveRefresh != null) liveRefresh.cancel();
    }

    private String key(Location l) {
        return l.getWorld().getName() + "," + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ();
    }

    private Location parseLocation(String raw) {
        if (raw == null) return null;
        String[] p = raw.split(",");
        if (p.length != 4) return null;
        World world = Bukkit.getWorld(p[0]);
        if (world == null) return null;
        try { return new Location(world, Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])); }
        catch (NumberFormatException ex) { return null; }
    }

    private boolean isAt(Player p, String configPath) {
        Location configured = parseLocation(getConfig().getString(configPath));
        return configured != null && configured.getWorld().equals(p.getWorld())
            && configured.getBlockX() == p.getLocation().getBlockX()
            && configured.getBlockY() == p.getLocation().getBlockY()
            && configured.getBlockZ() == p.getLocation().getBlockZ();
    }

    @EventHandler public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        if (e.getHand() != null && e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        String here = key(e.getClickedBlock().getLocation());

        String start = getConfig().getString("stations.start");
        if (start != null && start.equals(here)) {
            e.setCancelled(true);
            if (!isButton(e.getClickedBlock())) {
                p.sendMessage(ChatColor.RED + "[系统] 启动绑定方块已不再是按钮，请重新绑定。");
                return;
            }
            startRound(p);
            return;
        }

        if (!running || failed || success) {
            if (here.equals(getConfig().getString("stations.monitor")) || here.equals(getConfig().getString("stations.operator"))) {
                e.setCancelled(true);
                p.sendMessage(ChatColor.RED + "[系统] 紧急处置程序尚未启动或已结束。");
            }
            return;
        }

        if (here.equals(getConfig().getString("stations.monitor"))) {
            e.setCancelled(true);
            openMonitor(p);
        } else if (here.equals(getConfig().getString("stations.operator"))) {
            e.setCancelled(true);
            openOperator(p);
        }
    }

    private boolean isButton(Block block) {
        return block.getType().name().endsWith("_BUTTON");
    }

    private boolean allowed(Player p, Role role) {
        if (playerRoles.get(p.getUniqueId()) != role) {
            p.sendMessage(ChatColor.RED + "[系统] 当前终端未授权。");
            return false;
        }
        return true;
    }

    private void openMonitor(Player p) {
        if (!allowed(p, Role.MONITOR)) return;
        Inventory inv = Bukkit.createInventory(null, 27, MONITOR_TITLE);
        renderMonitor(inv);
        p.openInventory(inv);
    }

    private void renderMonitor(Inventory inv) {
        set(inv, 10, Material.IRON_TRAPDOOR, "外部进气：" + (ventOpen ? "开启" : "已关闭"));
        set(inv, 11, Material.BARREL, "管道压力：" + (depressurized ? "已释放" : "未释放"));
        set(inv, 12, Material.COMPARATOR, "内部循环：" + (circulationStable ? "已稳定" : circulation ? "运行中" : "未启动"));
        set(inv, 13, Material.POTION, "药剂供给：" + (supplyDone ? "已完成" : supply ? "进行中" : "待机"));
        set(inv, 14, Material.COMPASS, "当前压力：" + String.format(Locale.US, "%.0f kPa", pressure));
        set(inv, 15, Material.GLASS_BOTTLE, "当前浓度：" + String.format(Locale.US, "%.0f%%", concentration));
        set(inv, 16, Material.IRON_DOOR, "隔离区域：" + (isolated ? "已封闭" : "未封闭"));
        set(inv, 22, Material.CLOCK, "剩余时间：" + format(remaining));
        set(inv, 26, Material.PAPER, success ? "处置成功" : failed ? "程序超时" : running ? "系统运行中" : "系统待机");
    }

    private void openOperator(Player p) {
        if (!allowed(p, Role.OPERATOR)) return;
        Inventory inv = Bukkit.createInventory(null, 27, OPERATOR_TITLE);
        renderOperator(inv);
        p.openInventory(inv);
    }

    private void renderOperator(Inventory inv) {
        set(inv, 10, Material.IRON_TRAPDOOR, "关闭外部进气");
        set(inv, 11, Material.BARREL, "管道泄压");
        set(inv, 12, Material.COMPARATOR, "启动内部循环");
        set(inv, 13, Material.POTION, "启动药剂供给");
        set(inv, 14, Material.ANVIL, "调整压力");
        set(inv, 15, Material.GLASS_BOTTLE, "调整浓度");
        set(inv, 16, Material.IRON_DOOR, "确认隔离区域已封闭");
        set(inv, 22, Material.REDSTONE_BLOCK, "启动紧急喷洒");
        set(inv, 26, Material.PAPER, "操作反馈请查看聊天栏");
    }

    private void set(Inventory inv, int slot, Material material, String name) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(ChatColor.WHITE + name);
        item.setItemMeta(meta);
        inv.setItem(slot, item);
    }

    private void refreshOpenViews() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Inventory top = p.getOpenInventory().getTopInventory();
            String title = ChatColor.stripColor(p.getOpenInventory().getTitle());
            if (title.equals(ChatColor.stripColor(MONITOR_TITLE)) && playerRoles.get(p.getUniqueId()) == Role.MONITOR) {
                renderMonitor(top);
            }
        }
    }

    @EventHandler public void onInventoryClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        String title = ChatColor.stripColor(e.getView().getTitle());
        if (!title.equals(ChatColor.stripColor(MONITOR_TITLE)) && !title.equals(ChatColor.stripColor(OPERATOR_TITLE))) return;
        e.setCancelled(true);
        if (e.getRawSlot() < 0 || e.getRawSlot() >= e.getView().getTopInventory().getSize()) return;
        if (!title.equals(ChatColor.stripColor(OPERATOR_TITLE))) return;
        if (!running || failed || success || !allowed(p, Role.OPERATOR)) return;

        switch (e.getRawSlot()) {
            case 10 -> closeVent(p);
            case 11 -> depressurize(p);
            case 12 -> startCirculation(p);
            case 13 -> startSupply(p);
            case 14 -> askNumber(p, true);
            case 15 -> askNumber(p, false);
            case 16 -> confirmIsolation(p);
            case 22 -> release(p);
            default -> { }
        }
        if (p.isOnline() && !pendingInput.containsKey(p.getUniqueId())) {
            Bukkit.getScheduler().runTask(this, () -> {
                if (p.isOnline() && ChatColor.stripColor(p.getOpenInventory().getTitle()).equals(ChatColor.stripColor(OPERATOR_TITLE))) {
                    renderOperator(p.getOpenInventory().getTopInventory());
                }
            });
        }
    }

    private void closeVent(Player p) {
        if (!depressurized) {
            p.sendMessage(ChatColor.RED + "[操作失败] 管道内部压力尚未释放。");
            return;
        }
        ventOpen = false;
        p.sendMessage(ChatColor.GREEN + "[操作成功] 外部进气阀已关闭。");
        broadcast("[系统广播] 外部气体隔离程序已完成。");
    }

    private void depressurize(Player p) {
        if (!ventOpen) {
            p.sendMessage(ChatColor.RED + "[操作失败] 外部进气阀已关闭，无需重复泄压。");
            return;
        }
        depressurized = true;
        p.sendMessage(ChatColor.GREEN + "[操作成功] 管道压力已释放至安全范围。");
    }

    private void startCirculation(Player p) {
        if (ventOpen) {
            p.sendMessage(ChatColor.RED + "[操作失败] 外部进气尚未关闭。");
            return;
        }
        if (circulationStable) {
            p.sendMessage("内部循环已稳定。");
            return;
        }
        if (circulation) {
            p.sendMessage("内部循环正在稳定，请稍候。");
            return;
        }
        circulation = true;
        p.sendMessage("内部循环系统已启动，正在等待稳定……");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (running && !failed && !success) {
                circulationStable = true;
                broadcast("[系统广播] 内部循环系统已达到稳定状态。");
            }
        }, 100L);
    }

    private void startSupply(Player p) {
        if (!circulationStable) {
            p.sendMessage(ChatColor.RED + "[操作失败] 内部循环尚未达到稳定状态。");
            return;
        }
        if (supplyDone) {
            p.sendMessage("药剂供给已完成。");
            return;
        }
        if (supply) {
            p.sendMessage("药剂供给正在进行，请稍候。");
            return;
        }
        supply = true;
        p.sendMessage("药剂供给系统已启动，请等待完成。");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (running && !failed && !success) {
                supplyDone = true;
                broadcast("[系统广播] 镇静剂供给程序已完成。");
            }
        }, 100L);
    }

    private void confirmIsolation(Player p) {
        isolated = true;
        p.sendMessage(ChatColor.GREEN + "[操作成功] 已登记隔离区域封闭状态。");
    }

    private void askNumber(Player p, boolean isPressure) {
        p.closeInventory();
        pendingInput.put(p.getUniqueId(), isPressure);
        p.sendMessage(ChatColor.YELLOW + "请输入" + (isPressure ? "压力（kPa）" : "浓度（%）") + "数值。输入 cancel 取消。");
    }

    @EventHandler public void onChat(AsyncPlayerChatEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        Boolean isPressure = pendingInput.remove(id);
        if (isPressure == null) return;
        e.setCancelled(true);
        String raw = e.getMessage().trim();
        Player player = e.getPlayer();
        if (raw.equalsIgnoreCase("cancel")) {
            Bukkit.getScheduler().runTask(this, () -> {
                player.sendMessage("已取消输入。");
                if (player.isOnline() && running && !failed && !success) openOperator(player);
            });
            return;
        }
        final double value;
        try { value = Double.parseDouble(raw); }
        catch (NumberFormatException ex) {
            Bukkit.getScheduler().runTask(this, () -> {
                player.sendMessage(ChatColor.RED + "请输入有效数字。");
                if (player.isOnline() && running && !failed && !success) openOperator(player);
            });
            return;
        }
        Bukkit.getScheduler().runTask(this, () -> {
            if (isPressure) {
                pressure = value;
                pressureSet = Math.abs(value - 120.0) < 0.001;
            } else {
                concentration = value;
                concentrationSet = Math.abs(value - 80.0) < 0.001;
            }
            boolean accepted = isPressure ? pressureSet : concentrationSet;
            player.sendMessage(accepted ? ChatColor.GREEN + "参数已接受。" : ChatColor.RED + "参数校准未通过，请重新检查输入参数。");
            if (pressureSet && concentrationSet) broadcast("[系统广播] 喷洒参数校准已完成。");
            if (player.isOnline() && running && !failed && !success) openOperator(player);
        });
    }

    private void release(Player p) {
        if (ventOpen || !circulationStable || !supplyDone || !pressureSet || !concentrationSet || !isolated) {
            p.sendMessage(ChatColor.RED + "[操作失败] 喷洒前置条件未全部满足。请与监控员确认设备状态及隔离条件。");
            return;
        }
        success = true;
        running = false;
        if (ticker != null) ticker.cancel();
        Bukkit.broadcastMessage("§b利维坦 · 生物安全应急控制系统");
        Bukkit.broadcastMessage("§a紧急处置程序完成");
        Bukkit.broadcastMessage("§a镇静剂喷洒成功");
        Bukkit.broadcastMessage("§a隔离区域内的镇静剂已完成释放。系统运行成功。");
        closePuzzleInventories();
    }

    private void closePuzzleInventories() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            String title = ChatColor.stripColor(player.getOpenInventory().getTitle());
            if (title.equals(ChatColor.stripColor(MONITOR_TITLE)) || title.equals(ChatColor.stripColor(OPERATOR_TITLE))) player.closeInventory();
        }
    }

    private void broadcast(String message) { Bukkit.broadcastMessage(message); }
    private String format(int seconds) { return String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60); }

    private void startRound(CommandSender sender) {
        if (running) {
            sender.sendMessage(ChatColor.RED + "紧急处置程序已经在运行。");
            return;
        }
        if (success || failed) resetState();
        if (parseLocation(getConfig().getString("stations.monitor")) == null || parseLocation(getConfig().getString("stations.operator")) == null) {
            sender.sendMessage(ChatColor.RED + "请先绑定 B 监控终端和 C 操作终端。");
            return;
        }
        boolean hasMonitor = playerRoles.containsValue(Role.MONITOR) && Bukkit.getOnlinePlayers().stream().anyMatch(p -> playerRoles.get(p.getUniqueId()) == Role.MONITOR);
        boolean hasOperator = playerRoles.containsValue(Role.OPERATOR) && Bukkit.getOnlinePlayers().stream().anyMatch(p -> playerRoles.get(p.getUniqueId()) == Role.OPERATOR);
        if (!hasMonitor || !hasOperator) {
            sender.sendMessage(ChatColor.RED + "请确保 B 监控员和 C 操作员均已在线并分配角色。");
            return;
        }
        resetState();
        running = true;
        ticker = Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (!running) return;
            remaining--;
            if (remaining == 300 || remaining == 180 || remaining == 60 || remaining == 30 || remaining == 10) {
                broadcast("[系统广播] 紧急处置剩余时间：" + format(remaining) + "。");
            }
            if (remaining <= 0) {
                running = false;
                failed = true;
                broadcast("§c紧急处置程序超时。所有操作权限已锁定。");
                closePuzzleInventories();
                if (ticker != null) ticker.cancel();
            }
        }, 20L, 20L);
        broadcast("§e紧急处置程序已启动。倒计时 6 分钟。各区域开始任务。");
        sender.sendMessage(ChatColor.GREEN + "六分钟紧急处置程序已启动。");
    }

    private void resetState() {
        running = false;
        failed = false;
        success = false;
        remaining = ROUND_SECONDS;
        ventOpen = true;
        depressurized = false;
        circulation = false;
        circulationStable = false;
        supply = false;
        supplyDone = false;
        isolated = true;
        pressure = 105.0;
        concentration = 65.0;
        pressureSet = false;
        concentrationSet = false;
        pendingInput.clear();
        if (ticker != null) ticker.cancel();
    }

    private void loadRoles() {
        playerRoles.clear();
        if (!getConfig().isConfigurationSection("roles")) return;
        for (String id : getConfig().getConfigurationSection("roles").getKeys(false)) {
            try { playerRoles.put(UUID.fromString(id), Role.valueOf(getConfig().getString("roles." + id, ""))); }
            catch (IllegalArgumentException ignored) { getLogger().warning("Invalid saved role for UUID " + id); }
        }
    }

    private void bindTarget(Player p, String path, boolean buttonOnly) {
        Block target = p.getTargetBlockExact(6);
        if (target == null) {
            p.sendMessage(ChatColor.RED + "请先看向要绑定的方块（距离不超过 6 格）。");
            return;
        }
        if (buttonOnly && !isButton(target)) {
            p.sendMessage(ChatColor.RED + "启动触发器必须绑定一个按钮方块。");
            return;
        }
        getConfig().set(path, key(target.getLocation()));
        saveConfig();
        p.sendMessage(ChatColor.GREEN + "绑定成功：" + path + " -> " + key(target.getLocation()));
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) return false;
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "start" -> startRound(sender);
            case "stop" -> {
                running = false;
                if (ticker != null) ticker.cancel();
                closePuzzleInventories();
                sender.sendMessage("程序已停止。");
            }
            case "reset" -> {
                resetState();
                closePuzzleInventories();
                sender.sendMessage("设备状态已重置。");
            }
            case "status" -> sender.sendMessage("running=" + running + ", remaining=" + format(remaining) + ", ventOpen=" + ventOpen + ", depressurized=" + depressurized + ", circulationStable=" + circulationStable + ", supplyDone=" + supplyDone + ", pressure=" + pressure + ", concentration=" + concentration);
            case "monitor" -> { if (sender instanceof Player p) openMonitor(p); }
            case "console" -> { if (sender instanceof Player p) openOperator(p); }
            case "setmonitor" -> { if (sender instanceof Player p) bindTarget(p, "stations.monitor", false); }
            case "setconsole" -> { if (sender instanceof Player p) bindTarget(p, "stations.operator", false); }
            case "setstart" -> { if (sender instanceof Player p) bindTarget(p, "stations.start", true); }
            case "role" -> {
                if (args.length != 3 || !(args[1].equalsIgnoreCase("monitor") || args[1].equalsIgnoreCase("operator"))) {
                    sender.sendMessage("用法：/mipbc role <monitor|operator> <玩家名>");
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    sender.sendMessage("玩家不在线。");
                    return true;
                }
                Role role = args[1].equalsIgnoreCase("monitor") ? Role.MONITOR : Role.OPERATOR;
                playerRoles.put(target.getUniqueId(), role);
                getConfig().set("roles." + target.getUniqueId(), role.name());
                saveConfig();
                sender.sendMessage("已分配角色：" + role + " -> " + target.getName());
            }
            case "reload" -> {
                reloadConfig();
                loadRoles();
                sender.sendMessage("配置已重载。");
            }
            default -> { return false; }
        }
        return true;
    }
}
