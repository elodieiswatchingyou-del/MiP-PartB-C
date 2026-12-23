package com.enigma.mip.partBC;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class MiPPartBC extends JavaPlugin implements Listener, CommandExecutor {
    private static final int ROUND_SECONDS=360;
    private final Map<String,UUID> roles=new HashMap<>();
    private final Map<UUID,Role> playerRoles=new HashMap<>();
    private BukkitTask ticker;
    private boolean running=false, failed=false, success=false;
    private int remaining=ROUND_SECONDS;
    private boolean ventOpen=true, depressurized=false, circulation=false, circulationStable=false, supply=false, supplyDone=false, isolated=true;
    private double pressure=105.0, concentration=65.0;
    private boolean pressureSet=false, concentrationSet=false;
    private enum Role { MONITOR, OPERATOR }

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this,this);
        Objects.requireNonNull(getCommand("mipbc")).setExecutor(this);
        loadRoles();
        getLogger().info("MiP-PartB-C enabled. Round length: 360 seconds.");
    }
    @Override public void onDisable() { if(ticker!=null) ticker.cancel(); }

    @EventHandler public void onInteract(PlayerInteractEvent e) {
        if(!running || failed || success || e.getClickedBlock()==null) return;
        // Right-click a configured station block to open the role interface.
        String monitor=getConfig().getString("stations.monitor");
        String operator=getConfig().getString("stations.operator");
        String here=key(e.getClickedBlock().getLocation());
        if(here.equals(monitor)) { e.setCancelled(true); openMonitor(e.getPlayer()); }
        else if(here.equals(operator)) { e.setCancelled(true); openOperator(e.getPlayer()); }
    }
    private String key(Location l){ return l.getWorld().getName()+","+l.getBlockX()+","+l.getBlockY()+","+l.getBlockZ(); }

    private void openMonitor(Player p) {
        if(!allowed(p,Role.MONITOR)) return;
        Inventory inv=Bukkit.createInventory(null,27,ChatColor.DARK_AQUA+"应急监控终端");
        set(inv,10,Material.IRON_TRAPDOOR,"外部进气："+(ventOpen?"开启":"已关闭"));
        set(inv,11,Material.BARREL,"管道压力："+(depressurized?"已释放":"未释放"));
        set(inv,12,Material.COMPARATOR,"内部循环："+(circulationStable?"已稳定":circulation?"运行中":"未启动"));
        set(inv,13,Material.POTION,"药剂供给："+(supplyDone?"已完成":supply?"进行中":"待机"));
        set(inv,14,Material.COMPASS,"当前压力："+String.format(Locale.US,"%.0f kPa",pressure));
        set(inv,15,Material.GLASS_BOTTLE,"当前浓度："+String.format(Locale.US,"%.0f%%",concentration));
        set(inv,16,Material.IRON_DOOR,"隔离区域："+(isolated?"已封闭":"未封闭"));
        set(inv,22,Material.CLOCK,"剩余时间："+format(remaining));
        p.openInventory(inv);
    }
    private void openOperator(Player p) {
        if(!allowed(p,Role.OPERATOR)) return;
        Inventory inv=Bukkit.createInventory(null,27,ChatColor.DARK_RED+"应急操作终端");
        set(inv,10,Material.IRON_TRAPDOOR,"关闭外部进气");
        set(inv,11,Material.BARREL,"管道泄压");
        set(inv,12,Material.COMPARATOR,"启动内部循环");
        set(inv,13,Material.POTION,"启动药剂供给");
        set(inv,14,Material.ANVIL,"调整压力");
        set(inv,15,Material.GLASS_BOTTLE,"调整浓度");
        set(inv,22,Material.REDSTONE_BLOCK,"启动紧急喷洒");
        p.openInventory(inv);
    }
    private void set(Inventory inv,int slot,Material mat,String name){ ItemStack it=new ItemStack(mat); ItemMeta m=it.getItemMeta(); m.setDisplayName(ChatColor.WHITE+name); it.setItemMeta(m); inv.setItem(slot,it); }

    @EventHandler public void onClick(InventoryClickEvent e) {
        if(!(e.getWhoClicked() instanceof Player p)) return;
        String title=ChatColor.stripColor(e.getView().getTitle());
        if(!title.equals("应急监控终端") && !title.equals("应急操作终端")) return;
        e.setCancelled(true);
        if(!title.equals("应急操作终端") || !allowed(p,Role.OPERATOR) || !running || failed || success) return;
        switch(e.getRawSlot()) {
            case 10 -> closeVent(p);
            case 11 -> depressurize(p);
            case 12 -> startCirculation(p);
            case 13 -> startSupply(p);
            case 14 -> askNumber(p,true);
            case 15 -> askNumber(p,false);
            case 22 -> release(p);
        }
        if(p.getOpenInventory()!=null) Bukkit.getScheduler().runTask(this,()->{ if(p.isOnline() && p.getOpenInventory().getTopInventory().getSize()==27) openOperator(p); });
    }
    private boolean allowed(Player p,Role r) {
        Role assigned=playerRoles.get(p.getUniqueId());
        if(assigned!=r) { p.sendMessage(ChatColor.RED+"[系统] 当前终端未授权。"); return false; }
        return true;
    }
    private void closeVent(Player p) {
        if(!depressurized){ p.sendMessage(ChatColor.RED+"[操作失败] 管道内部压力尚未释放。请先执行泄压操作。"); return; }
        ventOpen=false; p.sendMessage(ChatColor.GREEN+"[操作成功] 外部进气阀已关闭。"); broadcast("[系统广播] 外部气体隔离程序已完成。");
    }
    private void depressurize(Player p) {
        if(!ventOpen){ p.sendMessage(ChatColor.RED+"[操作失败] 外部进气阀已关闭，无需重复泄压。"); return; }
        depressurized=true; p.sendMessage(ChatColor.GREEN+"管道压力已释放至安全范围。"); Bukkit.broadcastMessage("[监控更新] 管道压力已达到安全范围。");
    }
    private void startCirculation(Player p) {
        if(ventOpen){ p.sendMessage(ChatColor.RED+"[操作失败] 外部进气尚未关闭。"); return; }
        if(circulationStable){ p.sendMessage("内部循环已稳定。"); return; }
        circulation=true; p.sendMessage("内部循环系统已启动，正在等待稳定……");
        Bukkit.getScheduler().runTaskLater(this,()->{ if(running&&!failed&&!success){ circulationStable=true; broadcast("[系统广播] 内部循环系统已达到稳定状态。"); } },100L);
    }
    private void startSupply(Player p) {
        if(!circulationStable){ p.sendMessage(ChatColor.RED+"[操作失败] 内部循环尚未达到稳定状态。"); return; }
        if(supplyDone){ p.sendMessage("药剂供给已完成。"); return; }
        supply=true; p.sendMessage("药剂供给系统已启动，请等待完成。");
        Bukkit.getScheduler().runTaskLater(this,()->{ if(running&&!failed&&!success){ supplyDone=true; broadcast("[系统广播] 镇静剂供给程序已完成。"); } },100L);
    }
    private void askNumber(Player p,boolean isPressure) {
        p.closeInventory();
        p.sendMessage(ChatColor.YELLOW+"请在聊天栏输入目标"+(isPressure?"压力（kPa）":"浓度（%）")+"数值。输入 cancel 取消。");
        pendingInput.put(p.getUniqueId(),isPressure);
    }
    private final Map<UUID,Boolean> pendingInput=new ConcurrentHashMap<>();
    @EventHandler public void onChat(org.bukkit.event.player.AsyncPlayerChatEvent e) {
        Boolean isPressure=pendingInput.remove(e.getPlayer().getUniqueId());
        if(isPressure==null) return;
        e.setCancelled(true);
        String raw=e.getMessage().trim();
        if(raw.equalsIgnoreCase("cancel")){ e.getPlayer().sendMessage("已取消输入。"); return; }
        double value;
        try{ value=Double.parseDouble(raw); }catch(NumberFormatException ex){ e.getPlayer().sendMessage(ChatColor.RED+"请输入有效数字。"); return; }
        Bukkit.getScheduler().runTask(this,()->{
            if(isPressure){ pressure=value; pressureSet=Math.abs(value-120.0)<0.001; }
            else { concentration=value; concentrationSet=Math.abs(value-80.0)<0.001; }
            e.getPlayer().sendMessage((isPressure?pressureSet:concentrationSet)?ChatColor.GREEN+"参数已接受。":ChatColor.RED+"参数校准未通过，请重新检查输入参数。");
            if(pressureSet&&concentrationSet) broadcast("[系统广播] 喷洒参数校准已完成。");
        });
    }
    private void release(Player p) {
        if(ventOpen||!circulationStable||!supplyDone||!pressureSet||!concentrationSet||!isolated){
            p.sendMessage(ChatColor.RED+"[操作失败] 喷洒前置条件未全部满足。请与监控员确认设备状态及隔离条件。"); return;
        }
        success=true; running=false; if(ticker!=null)ticker.cancel();
        Bukkit.broadcastMessage("§b利维坦 · 生物安全应急控制系统");
        Bukkit.broadcastMessage("§a紧急处置程序完成。镇静剂喷洒成功。");
        Bukkit.broadcastMessage("§a隔离区域内的镇静剂已完成释放。系统运行成功。");
    }
    private void broadcast(String s){ Bukkit.broadcastMessage(s); }
    private String format(int sec){ return String.format(Locale.US,"%02d:%02d",sec/60,sec%60); }

    @Override public boolean onCommand(CommandSender s,Command c,String label,String[] a) {
        if(a.length==0)return false;
        switch(a[0].toLowerCase(Locale.ROOT)){
            case "start" -> {
                resetState(); running=true; remaining=ROUND_SECONDS;
                ticker=Bukkit.getScheduler().runTaskTimer(this,()->{
                    if(!running)return;
                    remaining--;
                    if(remaining==300||remaining==180||remaining==60||remaining==30||remaining==10) Bukkit.broadcastMessage("[系统广播] 紧急处置剩余时间："+format(remaining)+"。");
                    if(remaining<=0){ running=false; failed=true; Bukkit.broadcastMessage("§c紧急处置失败：程序超时，所有操作权限已锁定。"); if(ticker!=null)ticker.cancel(); }
                },20L,20L);
                s.sendMessage("六分钟紧急处置程序已启动。");
            }
            case "stop" -> { running=false; if(ticker!=null)ticker.cancel(); s.sendMessage("程序已停止。"); }
            case "reset" -> { resetState(); s.sendMessage("设备状态已重置。"); }
            case "status" -> s.sendMessage("running="+running+", remaining="+format(remaining)+", ventOpen="+ventOpen+", depressurized="+depressurized+", circulationStable="+circulationStable+", supplyDone="+supplyDone+", pressure="+pressure+", concentration="+concentration);
            case "monitor" -> { if(s instanceof Player p) openMonitor(p); }
            case "console" -> { if(s instanceof Player p) openOperator(p); }
            case "setmonitor" -> { if(s instanceof Player p){ getConfig().set("stations.monitor",key(p.getLocation().getBlock().getLocation())); saveConfig(); s.sendMessage("已绑定 B 监控终端方块。"); } }
            case "setconsole" -> { if(s instanceof Player p){ getConfig().set("stations.operator",key(p.getLocation().getBlock().getLocation())); saveConfig(); s.sendMessage("已绑定 C 操作终端方块。"); } }
            case "role" -> {
                if(a.length!=3){ s.sendMessage("用法：/mipbc role <monitor|operator> <玩家>"); return true; }
                Player target=Bukkit.getPlayerExact(a[2]); if(target==null){s.sendMessage("玩家不在线。");return true;}
                Role role=a[1].equalsIgnoreCase("monitor")?Role.MONITOR:Role.OPERATOR;
                playerRoles.put(target.getUniqueId(),role); getConfig().set("roles."+target.getUniqueId(),role.name()); saveConfig();
                s.sendMessage("已分配角色："+role+" -> "+target.getName());
            }
            case "reload" -> { reloadConfig(); loadRoles(); s.sendMessage("配置已重载。"); }
            default -> { return false; }
        }
        return true;
    }
    private void loadRoles(){
        for(String id:getConfig().getConfigurationSection("roles")==null?Collections.<String>emptyList():getConfig().getConfigurationSection("roles").getKeys(false)){
            try{ playerRoles.put(UUID.fromString(id),Role.valueOf(getConfig().getString("roles."+id))); }catch(Exception ignored){}
        }
    }
    private void resetState(){
        running=false; failed=false; success=false; remaining=ROUND_SECONDS;
        ventOpen=true; depressurized=false; circulation=false; circulationStable=false; supply=false; supplyDone=false;
        pressure=105; concentration=65; pressureSet=false; concentrationSet=false; isolated=true;
        pendingInput.clear();
    }
}