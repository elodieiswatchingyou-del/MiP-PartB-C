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
    private final Map<UUID, Map<Integer, OperatorAction>> operatorLayouts = new HashMap<>();
    private BukkitTask ticker;
    private BukkitTask liveRefresh;
    private boolean running, failed, success;
    private int remaining = ROUND_SECONDS;

    private boolean ventOpen, depressurized, circulation, circulationStable, supply, supplyDone, isolated;
    private double pressure, concentration;
    private boolean pressureSet, concentrationSet;

    private enum Role { MONITOR, OPERATOR }
    private enum OperatorAction {
        CLOSE_VENT, DEPRESSURIZE, START_CIRCULATION, START_SUPPLY,
        SET_PRESSURE, SET_CONCENTRATION, CONFIRM_ISOLATION, RELEASE
    }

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

        String bindMonitor = getConfig().getString("stations.bind-monitor");
        if (bindMonitor != null && !bindMonitor.isBlank() && bindMonitor.equals(here)) {
            e.setCancelled(true);
            if (!isButton(e.getClickedBlock())) {
                p.sendMessage(ChatColor.RED + "[系统] 监控员身份绑定按钮已不再是按钮，请管理员重新绑定。");
                return;
            }
            if (running) {
                p.sendMessage(ChatColor.RED + "[系统] 程序运行期间不能更改身份绑定。");
                return;
            }
            claimRole(p, Role.MONITOR);
            return;
        }

        String bindOperator = getConfig().getString("stations.bind-operator");
        if (bindOperator != null && !bindOperator.isBlank() && bindOperator.equals(here)) {
            e.setCancelled(true);
            if (!isButton(e.getClickedBlock())) {
                p.sendMessage(ChatColor.RED + "[系统] 操作员身份绑定按钮已不再是按钮，请管理员重新绑定。");
                return;
            }
            if (running) {
                p.sendMessage(ChatColor.RED + "[系统] 程序运行期间不能更改身份绑定。");
                return;
            }
            claimRole(p, Role.OPERATOR);
            return;
        }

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

    private UUID roleHolder(Role role) {
        for (Map.Entry<UUID, Role> entry : playerRoles.entrySet()) {
            if (entry.getValue() == role) return entry.getKey();
        }
        return null;
    }

    private void claimRole(Player p, Role role) {
        UUID id = p.getUniqueId();
        Role current = playerRoles.get(id);
        if (current == role) {
            sendRoleIntroduction(p, role);
            return;
        }
        if (current != null) {
            p.sendMessage(ChatColor.RED + "[系统] 你已登记为另一岗位，不能同时担任监控员和操作员。");
            return;
        }
        UUID occupied = roleHolder(role);
        if (occupied != null && !occupied.equals(id)) {
            String name = Optional.ofNullable(Bukkit.getOfflinePlayer(occupied).getName()).orElse("未知玩家");
            p.sendMessage(ChatColor.RED + "[系统] " + roleLabel(role) + " 已由 " + name + " 认领。");
            return;
        }
        playerRoles.put(id, role);
        getConfig().set("roles." + id, role.name());
        saveConfig();
        sendRoleIntroduction(p, role);
    }

    private String roleLabel(Role role) {
        return role == Role.MONITOR ? "监控员" : "操作员";
    }

    private void sendRoleIntroduction(Player p, Role role) {
        if (role == Role.MONITOR) {
            p.sendMessage(ChatColor.GOLD + ChatColor.BOLD.toString() + "监控员");
            p.sendMessage(ChatColor.GREEN + "身份绑定成功，你已登记为监控员。");
            p.sendMessage("你的职责是持续监控系统运行状态，观察各项实时数据，并将重要信息及时反馈给操作员，协助其判断当前系统状况。");
            p.sendMessage("请点击前方的电视，判断当前系统状况。");
        } else {
            p.sendMessage(ChatColor.GOLD + ChatColor.BOLD.toString() + "操作员");
            p.sendMessage(ChatColor.GREEN + "身份绑定成功，你已登记为操作员。");
            p.sendMessage("你的职责是根据档案查询者提供的操作顺序，以及监控员反馈的实时系统信息，执行各项设备操作。请点击前方的系统操作台，进入控制界面。");
            p.sendMessage(ChatColor.YELLOW + "注意：操作前请确认档案查询者提供的指令，并结合监控员反馈的信息判断当前系统状态。错误操作可能影响后续流程。");
        }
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
        Map<Integer, OperatorAction> layout = createOperatorLayout();
        operatorLayouts.put(p.getUniqueId(), layout);
        renderOperator(inv, layout);
        p.openInventory(inv);
    }

    private Map<Integer, OperatorAction> createOperatorLayout() {
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < 27; i++) slots.add(i);
        Collections.shuffle(slots);
        OperatorAction[] actions = OperatorAction.values();
        Map<Integer, OperatorAction> layout = new HashMap<>();
        for (int i = 0; i < actions.length; i++) layout.put(slots.get(i), actions[i]);
        return layout;
    }

    private void renderOperator(Inventory inv, Map<Integer, OperatorAction> layout) {
        inv.clear();
        for (Map.Entry<Integer, OperatorAction> entry : layout.entrySet()) {
            switch (entry.getValue()) {
                case CLOSE_VENT -> set(inv, entry.getKey(), Material.IRON_TRAPDOOR, "关闭外部进气");
                case DEPRESSURIZE -> set(inv, entry.getKey(), Material.BARREL, "管道泄压");
                case START_CIRCULATION -> set(inv, entry.getKey(), Material.COMPARATOR, "启动内部循环");
                case START_SUPPLY -> set(inv, entry.getKey(), Material.POTION, "启动药剂供给");
                case SET_PRESSURE -> set(inv, entry.getKey(), Material.ANVIL, "调整压力");
                case SET_CONCENTRATION -> set(inv, entry.getKey(), Material.GLASS_BOTTLE, "调整浓度");
                case CONFIRM_ISOLATION -> set(inv, entry.getKey(), Material.IRON_DOOR, "确认隔离区域已封闭");
                case RELEASE -> set(inv, entry.getKey(), Material.REDSTONE_BLOCK, "启动紧急喷洒");
            }
        }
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

        Map<Integer, OperatorAction> layout = operatorLayouts.get(p.getUniqueId());
        OperatorAction action = layout == null ? null : layout.get(e.getRawSlot());
        if (action == null) return;

        switch (action) {
            case CLOSE_VENT -> closeVent(p);
            case DEPRESSURIZE -> depressurize(p);
            case START_CIRCULATION -> startCirculation(p);
            case START_SUPPLY -> startSupply(p);
            case SET_PRESSURE -> askNumber(p, true);
            case SET_CONCENTRATION -> askNumber(p, false);
            case CONFIRM_ISOLATION -> confirmIsolation(p);
            case RELEASE -> release(p);
        }
        if (p.isOnline() && !pendingInput.containsKey(p.getUniqueId())) {
            Bukkit.getScheduler().runTask(this, () -> {
                if (p.isOnline() && ChatColor.stripColor(p.getOpenInventory().getTitle()).equals(ChatColor.stripColor(OPERATOR_TITLE))) {
                    Map<Integer, OperatorAction> currentLayout = operatorLayouts.get(p.getUniqueId());
                    if (currentLayout != null) renderOperator(p.getOpenInventory().getTopInventory(), currentLayout);
                }
            });
        }
    }

    private void closeVent(Player p) {
        if (!depressurized) {
            reportMonitor("关闭外部进气阀失败：管道内部压力尚未释放。");
            acknowledgeOperator(p);
            return;
        }
        ventOpen = false;
        reportMonitor("外部进气阀已关闭，外部气体隔离程序完成。");
        acknowledgeOperator(p);
    }

    private void depressurize(Player p) {
        if (!ventOpen) {
            reportMonitor("管道泄压未执行：外部进气阀已经关闭。");
            acknowledgeOperator(p);
            return;
        }
        depressurized = true;
        reportMonitor("管道压力已释放至安全范围。");
        acknowledgeOperator(p);
    }

    private void startCirculation(Player p) {
        if (ventOpen) {
            reportMonitor("内部循环启动失败：外部进气尚未关闭。");
            acknowledgeOperator(p);
            return;
        }
        if (circulationStable) {
            reportMonitor("内部循环已经处于稳定状态。");
            acknowledgeOperator(p);
            return;
        }
        if (circulation) {
            reportMonitor("内部循环正在稳定，请稍候。");
            acknowledgeOperator(p);
            return;
        }
        circulation = true;
        reportMonitor("内部循环系统已启动，正在等待稳定……");
        acknowledgeOperator(p);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (running && !failed && !success) {
                circulationStable = true;
                reportMonitor("内部循环系统已达到稳定状态。");
            }
        }, 100L);
    }

    private void startSupply(Player p) {
        if (!circulationStable) {
            reportMonitor("药剂供给启动失败：内部循环尚未达到稳定状态。");
            acknowledgeOperator(p);
            return;
        }
        if (supplyDone) {
            reportMonitor("药剂供给已经完成。");
            acknowledgeOperator(p);
            return;
        }
        if (supply) {
            reportMonitor("药剂供给正在进行，请稍候。");
            acknowledgeOperator(p);
            return;
        }
        supply = true;
        reportMonitor("药剂供给系统已启动，正在执行……");
        acknowledgeOperator(p);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (running && !failed && !success) {
                supplyDone = true;
                reportMonitor("镇静剂供给程序已完成。");
            }
        }, 100L);
    }

    private void confirmIsolation(Player p) {
        isolated = true;
        reportMonitor("操作员已登记隔离区域封闭状态。");
        acknowledgeOperator(p);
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
            reportMonitor((isPressure ? "压力" : "浓度") + "输入值：" + value
                + (accepted ? "，校准通过。" : "，校准未通过，需要重新输入。"));
            acknowledgeOperator(player);
            if (pressureSet && concentrationSet) reportMonitor("喷洒参数校准已完成。");
            if (player.isOnline() && running && !failed && !success) openOperator(player);
        });
    }

    private void release(Player p) {
        if (ventOpen || !circulationStable || !supplyDone || !pressureSet || !concentrationSet || !isolated) {
            reportMonitor("最终释放请求未通过：喷洒前置条件尚未全部满足。");
            acknowledgeOperator(p);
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

    private void reportMonitor(String message) {
        UUID monitorId = roleHolder(Role.MONITOR);
        Player monitor = monitorId == null ? null : Bukkit.getPlayer(monitorId);
        if (monitor != null && monitor.isOnline()) {
            monitor.sendMessage(ChatColor.AQUA + "[监控反馈] " + ChatColor.WHITE + message);
        }
    }

    private void acknowledgeOperator(Player p) {
        p.sendMessage(ChatColor.GRAY + "[系统] 操作指令已提交，请等待监控员反馈。");
    }
    private String format(int seconds) { return String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60); }

    private void startRound(CommandSender sender) {
        if (running) {
            sender.sendMessage(ChatColor.RED + "紧急处置程序已经在运行。");
            return;
        }
        if (success || failed) resetState();
        if (parseLocation(getConfig().getString("stations.monitor")) == null
            || parseLocation(getConfig().getString("stations.operator")) == null) {
            sender.sendMessage(ChatColor.RED + "[系统] 无法启动：B 监控终端或 C 操作终端尚未完成管理员设置。");
            return;
        }
        String[] requiredButtons = {"stations.bind-monitor", "stations.bind-operator", "stations.start"};
        for (String buttonPath : requiredButtons) {
            Location buttonLocation = parseLocation(getConfig().getString(buttonPath));
            if (buttonLocation == null || !isButton(buttonLocation.getBlock())) {
                sender.sendMessage(ChatColor.RED + "[系统] 无法启动：" + buttonPath + " 尚未正确绑定实体按钮。");
                return;
            }
        }
        UUID monitorId = roleHolder(Role.MONITOR);
        UUID operatorId = roleHolder(Role.OPERATOR);
        if (monitorId == null && operatorId == null) {
            sender.sendMessage(ChatColor.RED + "[系统] 无法启动：监控员与操作员都尚未完成身份绑定。");
            return;
        }
        if (monitorId == null) {
            sender.sendMessage(ChatColor.RED + "[系统] 无法启动：监控员尚未完成身份绑定。");
            return;
        }
        if (operatorId == null) {
            sender.sendMessage(ChatColor.RED + "[系统] 无法启动：操作员尚未完成身份绑定。");
            return;
        }
        if (monitorId.equals(operatorId)) {
            sender.sendMessage(ChatColor.RED + "[系统] 无法启动：监控员与操作员必须由两名不同玩家担任。");
            return;
        }
        Player monitorPlayer = Bukkit.getPlayer(monitorId);
        Player operatorPlayer = Bukkit.getPlayer(operatorId);
        if (monitorPlayer == null || operatorPlayer == null) {
            String missing = monitorPlayer == null && operatorPlayer == null
                ? "监控员与操作员均不在线"
                : monitorPlayer == null ? "监控员不在线" : "操作员不在线";
            sender.sendMessage(ChatColor.RED + "[系统] 无法启动：" + missing + "。请两名玩家同时在线后再试。");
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
        operatorLayouts.clear();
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
            case "setbindmonitor" -> { if (sender instanceof Player p) bindTarget(p, "stations.bind-monitor", true); }
            case "setbindoperator" -> { if (sender instanceof Player p) bindTarget(p, "stations.bind-operator", true); }
            case "clearroles" -> {
                if (running) {
                    sender.sendMessage(ChatColor.RED + "程序运行期间不能清除身份绑定。");
                    return true;
                }
                playerRoles.clear();
                getConfig().set("roles", null);
                saveConfig();
                sender.sendMessage(ChatColor.GREEN + "监控员/操作员身份绑定已清空。");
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
