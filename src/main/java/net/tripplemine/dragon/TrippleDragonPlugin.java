package net.tripplemine.dragon;

import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerAttemptPickupItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class TrippleDragonPlugin extends JavaPlugin implements Listener {
    private Object playerPointsApi;
    private Method pointsLook, pointsGive;
    private final Map<String, Map<String, Object>> cashoutRequests = new LinkedHashMap<>();
    private File requestsFile;
    private YamlConfiguration requestsYaml;
    private final Map<UUID, Double> damage = new ConcurrentHashMap<>();
    private final Map<UUID, String> names = new ConcurrentHashMap<>();
    private final Map<String, EggRecord> storedEggs = new HashMap<>();
    private NamespacedKey eventDragonKey, eggKey, eggIdKey;
    private UUID activeDragon;
    private BossBar dragonBar;
    private int bossBarTask = -1;
    private TrippleDragonFeatures features;
    private BukkitTask eggAnnouncementTask;
    private final Map<String, Long> eggAnnouncementSteps = new HashMap<>();

    public record EggRecord(UUID owner, String world, int x, int y, int z, long storedAt) {}

    @Override public void onEnable() {
        eventDragonKey = new NamespacedKey(this, "event_dragon");
        eggKey = new NamespacedKey(this, "event_egg");
        eggIdKey = new NamespacedKey(this, "egg_id");
        saveDefaultConfig();
        loadEggRecords();
        startEggAnnouncementTask();
        loadRequests();
        hookPlayerPoints();
        Bukkit.getPluginManager().registerEvents(this, this);
        features = new TrippleDragonFeatures(this);
        features.enable();
        if (getCommand("trippledragon") != null) getCommand("trippledragon").setExecutor(this::onCommand);
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            new TrippleDragonExpansion(this).register();
            getLogger().info("PlaceholderAPI expansion registered.");
        }
        dragonBar = Bukkit.createBossBar("§x§2§C§6§7§5§B§lTrippleMine §8» §aДракон", BarColor.GREEN, BarStyle.SOLID);
        dragonBar.setVisible(false);
        bossBarTask = Bukkit.getScheduler().scheduleSyncRepeatingTask(this, this::updateDragonBar, 0L, 10L);
        getLogger().info("TrippleDragon " + getPluginMeta().getVersion() + " enabled.");
    }

    @Override
    public void onDisable() {
        if (features != null) features.disable();
        if (eggAnnouncementTask != null) eggAnnouncementTask.cancel();
        removeActiveDragon();
        if (bossBarTask != -1) Bukkit.getScheduler().cancelTask(bossBarTask);
        if (dragonBar != null) dragonBar.removeAll();
        saveEggRecords();
    }

    private void removeActiveDragon() {
        if (activeDragon == null) return;

        Entity dragon = Bukkit.getEntity(activeDragon);
        if (dragon == null) {
            for (World world : Bukkit.getWorlds()) {
                dragon = world.getEntities().stream()
                        .filter(entity -> entity.getUniqueId().equals(activeDragon))
                        .findFirst()
                        .orElse(null);
                if (dragon != null) break;
            }
        }

        if (dragon != null && dragon.isValid()) {
            dragon.remove();
        }

        activeDragon = null;
    }

    private void hookPlayerPoints() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("PlayerPoints");
        playerPointsApi = null; pointsLook = pointsGive = null;
        if (plugin == null || !plugin.isEnabled()) {
            getLogger().warning("PlayerPoints not found.");
            return;
        }
        try {
            // PlayerPoints 3.x exposes the API through PlayerPoints.getInstance().getAPI().
            // Reflection keeps PlayerPoints optional and avoids bundling its classes.
            Method getApi = plugin.getClass().getMethod("getAPI");
            playerPointsApi = getApi.invoke(plugin);
            if (playerPointsApi == null) throw new IllegalStateException("getAPI() returned null");

            for (Method method : playerPointsApi.getClass().getMethods()) {
                if (method.getName().equals("give") && method.getParameterCount() == 2
                        && method.getParameterTypes()[0] == UUID.class
                        && method.getParameterTypes()[1] == int.class) pointsGive = method;
                if (method.getName().equals("look") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == UUID.class) pointsLook = method;
                // Compatibility with older PlayerPoints API variants.
                if (pointsGive == null && method.getName().equals("give") && method.getParameterCount() == 2
                        && method.getParameterTypes()[0] == String.class
                        && method.getParameterTypes()[1] == int.class) pointsGive = method;
                if (pointsLook == null && method.getName().equals("look") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == String.class) pointsLook = method;
            }
            if (pointsGive == null || pointsLook == null)
                throw new NoSuchMethodException("PlayerPointsAPI give/look methods not found");
            getLogger().info("PlayerPoints API connected successfully.");
        } catch (Exception ex) {
            playerPointsApi = null;
            getLogger().severe("PlayerPoints API connection failed: " + ex.getMessage());
        }
    }

    private void loadRequests() {
        requestsFile = new File(getDataFolder(), "cashout-requests.yml");
        requestsYaml = YamlConfiguration.loadConfiguration(requestsFile);
        cashoutRequests.clear();
        if (requestsYaml.isConfigurationSection("requests")) {
            for (String id : requestsYaml.getConfigurationSection("requests").getKeys(false)) {
                Map<String, Object> data = new LinkedHashMap<>();
                for (String key : requestsYaml.getConfigurationSection("requests." + id).getKeys(false))
                    data.put(key, requestsYaml.get("requests." + id + "." + key));
                cashoutRequests.put(id, data);
            }
        }
    }

    private void saveRequests() {
        if (requestsYaml == null) requestsYaml = new YamlConfiguration();
        requestsYaml.set("requests", null);
        for (Map.Entry<String, Map<String, Object>> entry : cashoutRequests.entrySet()) {
            for (Map.Entry<String, Object> field : entry.getValue().entrySet())
                requestsYaml.set("requests." + entry.getKey() + "." + field.getKey(), field.getValue());
        }
        try {
            if (!getDataFolder().exists()) getDataFolder().mkdirs();
            requestsYaml.save(requestsFile);
        } catch (Exception ex) {
            getLogger().severe("Could not save cashout requests: " + ex.getMessage());
        }
    }

    private void notifyAdmins(String message) {
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.isOp() || online.hasPermission("trippledragon.admin"))
                online.sendMessage(msg(message));
        }
        getLogger().info(message);
    }

    private void listRequests(CommandSender sender) {
        if (cashoutRequests.isEmpty()) {
            sender.sendMessage(msg("§7Заявок пока нет."));
            return;
        }
        sender.sendMessage(msg("§fЗаявки на выплату:"));
        for (Map.Entry<String, Map<String, Object>> entry : cashoutRequests.entrySet()) {
            Map<String, Object> r = entry.getValue();
            String status = String.valueOf(r.getOrDefault("status", "PENDING"));
            sender.sendMessage("§8• §e" + entry.getKey() + " §7| §f" + r.getOrDefault("name", "?")
                    + " §7| §6" + r.getOrDefault("amount-rub", "1500") + " ₽ §7| "
                    + (status.equals("PENDING") ? "§eОжидает" : status.equals("APPROVED") ? "§aОдобрена" : "§cОтклонена"));
        }
    }

    private void decideRequest(CommandSender sender, String id, boolean approve) {
        Map<String, Object> r = cashoutRequests.get(id);
        if (r == null) {
            sender.sendMessage(msg("§cЗаявка с таким ID не найдена."));
            return;
        }
        if (!"PENDING".equals(String.valueOf(r.getOrDefault("status", "PENDING")))) {
            sender.sendMessage(msg("§cЭта заявка уже обработана."));
            return;
        }
        r.put("status", approve ? "APPROVED" : "REJECTED");
        r.put("handled-by", sender.getName());
        r.put("handled-at", System.currentTimeMillis());
        saveRequests();
        String playerName = String.valueOf(r.getOrDefault("name", "игрок"));
        sender.sendMessage(msg(approve
                ? "§aЗаявка §e" + id + " §aодобрена. Выплату §f1500 ₽ §aнужно выполнить вручную."
                : "§cЗаявка §e" + id + " §cотклонена."));
        Player player = Bukkit.getPlayer(UUID.fromString(String.valueOf(r.get("player"))));
        if (player != null) player.sendMessage(msg(approve
                ? "§aЗаявка одобрена администрацией. Выплата будет выполнена вручную."
                : "§cЗаявка отклонена администрацией."));
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            sender.sendMessage(msg("§7Версия " + getPluginMeta().getVersion()));
            sender.sendMessage(msg("§7PlayerPoints: " + (playerPointsApi != null ? "§aподключён" : "§cне подключён")));
            sender.sendMessage(msg("§7Ивент: " + (activeDragon != null ? "§aактивен" : "§cне активен")));
            sender.sendMessage(msg("§7Яиц на хранении: §f" + storedEggs.size()));
            return true;
        }
        if (args[0].equalsIgnoreCase("egg")) return eggCommand(sender, args);
        if (features != null && features.handleCommand(sender, args)) return true;
        if (!sender.hasPermission("trippledragon.admin")) { sender.sendMessage(msg("§cНедостаточно прав.")); return true; }
        if (args[0].equalsIgnoreCase("requests")) {
            listRequests(sender);
            return true;
        }
        if (args[0].equalsIgnoreCase("request")) {
            if (args.length != 3 || !(args[1].equalsIgnoreCase("accept") || args[1].equalsIgnoreCase("reject"))) {
                sender.sendMessage(msg("§eИспользование: §f/td request <accept|reject> <ID>"));
                return true;
            }
            decideRequest(sender, args[2], args[1].equalsIgnoreCase("accept"));
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "reload" -> { reloadConfig(); hookPlayerPoints(); startEggAnnouncementTask(); if (features != null) features.reload(); sender.sendMessage(msg("§aКонфигурация перезагружена.")); }
            case "start" -> startEvent(sender);
            case "stop" -> stopEvent(sender, true);
            case "top" -> sendTop(sender);
            default -> sender.sendMessage("§e/td <status|start|stop|top|reload|egg exchange|egg cashout>");
        }
        return true;
    }

    private boolean eggCommand(CommandSender sender, String[] args) {
        if (args.length >= 2 && args[1].equalsIgnoreCase("give")) {
            if (!sender.isOp() && !sender.hasPermission("trippledragon.admin")) {
                sender.sendMessage(msg("§cНедостаточно прав."));
                return true;
            }
            if (args.length != 3) {
                sender.sendMessage(msg("§eИспользование: §f/td egg give <ник>"));
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[2]);
            if (target == null) {
                sender.sendMessage(msg("§cИгрок не найден или не в сети."));
                return true;
            }
            Map<Integer, ItemStack> leftovers = target.getInventory().addItem(createDragonEgg());
            if (!leftovers.isEmpty()) target.getWorld().dropItemNaturally(target.getLocation(), leftovers.values().iterator().next());
            sender.sendMessage(msg("§aЯйцо дракона выдано игроку §f" + target.getName() + "§a."));
            target.sendMessage(msg("§aТы получил §fособое яйцо дракона§a!"));
            return true;
        }
        if (!(sender instanceof Player player)) { sender.sendMessage("§cКоманда доступна только игроку."); return true; }
        if (args.length < 2) { player.sendMessage("§e/td egg time §7— посмотреть таймер\n§e/td egg exchange §7— обменять яйцо на кристаллы\n§e/td egg cashout §7— заявка после 7 дней в сундуке"); return true; }
        if (args[1].equalsIgnoreCase("time")) {
            EggRecord record = storedEggs.values().stream()
                    .filter(r -> r.owner().equals(player.getUniqueId()))
                    .findFirst().orElse(null);
            if (record == null) {
                player.sendMessage(msg("§cУ тебя нет яйца, зарегистрированного в сундуке."));
                return true;
            }
            long required = getConfig().getLong("egg.storage-days", 7) * 86400000L;
            long left = required - (System.currentTimeMillis() - record.storedAt());
            player.sendMessage(msg(left > 0
                    ? "§7До возможности подать заявку осталось: §e" + formatTime(left)
                    : "§aСрок хранения завершён! Используй §e/td egg cashout§a."));
            player.sendMessage(msg("§7Сундук: §f" + record.world() + " " + record.x() + ", " + record.y() + ", " + record.z()));
            return true;
        }
        if (args[1].equalsIgnoreCase("exchange")) {
            int value = getConfig().getInt("economy.egg-instant-value", 5000);
            if (!hasPlayerPoints()) { player.sendMessage(msg("§cPlayerPoints не подключён.")); return true; }
            ItemStack found = findEgg(player.getInventory());
            if (found == null) { player.sendMessage(msg("§cВ инвентаре нет яйца TrippleMine.")); return true; }
            try {
                if (!givePoints(player.getUniqueId(), player.getName(), value)) { player.sendMessage(msg("§cНе удалось начислить кристаллы. Яйцо сохранено.")); return true; }
                removeOne(found);
                player.sendMessage(msg("§aЯйцо обменяно на §e" + value + " §aкристаллов."));
            } catch (Exception ex) { getLogger().severe("Egg exchange error: " + ex); player.sendMessage(msg("§cОшибка обмена. Обратитесь к администрации.")); }
            return true;
        }
        if (args[1].equalsIgnoreCase("cashout")) {
            EggRecord record = storedEggs.values().stream().filter(r -> r.owner().equals(player.getUniqueId())).findFirst().orElse(null);
            if (record == null) { player.sendMessage(msg("§cСначала положи своё яйцо в обычный сундук мира world.")); return true; }
            long required = getConfig().getLong("egg.storage-days", 7) * 86400000L;
            long left = required - (System.currentTimeMillis() - record.storedAt());
            if (left > 0) { player.sendMessage(msg("§cЯйцо ещё хранится недостаточно долго. Осталось: §e" + formatTime(left))); return true; }
            String request = UUID.randomUUID().toString().substring(0, 8);
            Map<String, Object> requestData = new LinkedHashMap<>();
            requestData.put("player", player.getUniqueId().toString());
            requestData.put("name", player.getName());
            requestData.put("amount-rub", getConfig().getInt("egg.cashout-value-rub", 1500));
            requestData.put("egg-id", findEggIdAt(record));
            requestData.put("status", "PENDING");
            requestData.put("created-at", System.currentTimeMillis());
            cashoutRequests.put(request, requestData);
            saveRequests();
            removeStoredEgg(record);
            storedEggs.values().remove(record);
            saveEggRecords();
            player.sendMessage(msg("§aЗаявка на выплату создана. §7ID: " + request));
            player.sendMessage(msg("§7Выплата требует ручного подтверждения администрацией."));
            notifyAdmins("§eНовая заявка §f" + request + " §eот §f" + player.getName()
                    + " §7на §61500 ₽§7. §f/td requests");
            return true;
        }
        player.sendMessage("§e/td egg exchange или /td egg cashout"); return true;
    }

    private String findEggIdAt(EggRecord r) {
        World w = Bukkit.getWorld(r.world()); if (w == null) return "unknown";
        Block b = w.getBlockAt(r.x(), r.y(), r.z());
        if (!(b.getState() instanceof Chest chest)) return "missing";
        for (ItemStack item : chest.getBlockInventory().getContents()) if (isEgg(item)) return eggId(item);
        return "missing";
    }
    private void removeStoredEgg(EggRecord r) {
        World w = Bukkit.getWorld(r.world()); if (w == null) return;
        Block b = w.getBlockAt(r.x(), r.y(), r.z());
        if (b.getState() instanceof Chest chest) {
            Inventory inv = chest.getBlockInventory();
            for (int i=0;i<inv.getSize();i++) if (isEgg(inv.getItem(i))) { inv.setItem(i, null); break; }
        }
    }
    private static String formatTime(long ms) {
        long s=Math.max(0,ms/1000); return (s/86400)+"д "+((s%86400)/3600)+"ч "+((s%3600)/60)+"м";
    }
    private ItemStack findEgg(Inventory inv) { for (ItemStack item : inv.getContents()) if (isEgg(item)) return item; return null; }
    private void removeOne(ItemStack item) { if (item.getAmount() <= 1) item.setAmount(0); else item.setAmount(item.getAmount()-1); }
    private boolean isEgg(ItemStack item) { return item != null && item.getType() == org.bukkit.Material.DRAGON_EGG && item.hasItemMeta()
            && item.getItemMeta().getPersistentDataContainer().has(eggKey, PersistentDataType.BYTE); }
    private String eggId(ItemStack item) { return item.getItemMeta().getPersistentDataContainer().get(eggIdKey, PersistentDataType.STRING); }

    private void startEvent(CommandSender sender) {
        if (!getConfig().getBoolean("dragon-event.enabled", true)) { sender.sendMessage("§cИвенты отключены."); return; }
        if (activeDragon != null && Bukkit.getEntity(activeDragon) != null) { sender.sendMessage("§cИвент уже запущен."); return; }
        World end = Bukkit.getWorld(getConfig().getString("dragon-event.world", "world_the_end"));
        if (end == null || end.getEnvironment() != World.Environment.THE_END) { sender.sendMessage("§cЭнд не найден."); return; }
        EnderDragon dragon = end.getEntitiesByClass(EnderDragon.class).stream().findFirst().orElse(null);
        if (dragon == null) { Location spawn = end.getSpawnLocation().clone().add(0,70,0); dragon=(EnderDragon)end.spawnEntity(spawn, EntityType.ENDER_DRAGON); }
        var attribute=dragon.getAttribute(Attribute.MAX_HEALTH);
        if(attribute!=null){ attribute.setBaseValue(getConfig().getDouble("dragon-event.base-health",200)*Math.max(1,getConfig().getDouble("dragon-event.health-multiplier",5))); dragon.setHealth(attribute.getValue());}
        dragon.getPersistentDataContainer().set(eventDragonKey,PersistentDataType.BYTE,(byte)1);
        dragon.setCustomName(getConfig().getString("dragon-event.custom-name","§5§lДРАКОН ИВЕНТА")); dragon.setCustomNameVisible(true);
        dragon.setPhase(EnderDragon.Phase.CIRCLING);
        activeDragon=dragon.getUniqueId(); damage.clear(); names.clear();
        Bukkit.broadcastMessage(msg("§aОхота на дракона началась!"));
        sender.sendMessage("§aИвент запущен.");
    }
    private void stopEvent(CommandSender sender, boolean announce) {
        removeActiveDragon();
        damage.clear();
        names.clear();

        if (announce) {
            Bukkit.broadcastMessage(msg("§cИвент дракона остановлен!"));
        }

        sender.sendMessage("§aИвент остановлен. Дракон удалён.");
    }
    @EventHandler public void onDragonDamage(EntityDamageByEntityEvent e) {
        if(e.getEntity() instanceof EnderDragon d && d.getPersistentDataContainer().has(eventDragonKey,PersistentDataType.BYTE) && e.getDamager() instanceof Player p){
            damage.merge(p.getUniqueId(),e.getFinalDamage(),Double::sum); names.put(p.getUniqueId(),p.getName());
        }
        if(e.getDamager() instanceof EnderDragon d && d.getPersistentDataContainer().has(eventDragonKey,PersistentDataType.BYTE))
            e.setDamage(e.getDamage()*Math.max(1,getConfig().getDouble("dragon-event.damage-multiplier",3)));
    }
    @EventHandler public void onDragonDeath(EntityDeathEvent e) {
        if(!(e.getEntity() instanceof EnderDragon d)||!d.getPersistentDataContainer().has(eventDragonKey,PersistentDataType.BYTE)||activeDragon==null||!activeDragon.equals(d.getUniqueId()))return;
        Map.Entry<UUID,Double> winner=damage.entrySet().stream().max(Map.Entry.comparingByValue()).orElse(null);
        if(winner!=null){Player p=Bukkit.getPlayer(winner.getKey());ItemStack egg=createDragonEgg();
            if(p!=null&&p.isOnline())p.getInventory().addItem(egg);else d.getWorld().dropItemNaturally(d.getLocation(),egg);
            Bukkit.broadcastMessage("§d"+names.get(winner.getKey())+" §7победил! Урон: §f"+String.format(Locale.US,"%.1f",winner.getValue()));
        } else Bukkit.broadcastMessage("§cНикто не нанёс урон — яйцо не выдано.");
        activeDragon=null;damage.clear();names.clear();
    }
    private ItemStack createDragonEgg() {
        ItemStack item=new ItemStack(org.bukkit.Material.DRAGON_EGG);ItemMeta m=item.getItemMeta();
        m.setDisplayName(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                getConfig().getString("egg.item.display-name", "&5&lЯйцо дракона TrippleMine")));
        List<String> lore = getConfig().getStringList("egg.item.lore");
        if (lore.isEmpty()) lore = List.of("&7Награда за победу в охоте", "&7Обмен: &e%value% кристаллов", "&8TrippleDragon");
        List<String> coloredLore = new ArrayList<>();
        for (String line : lore) coloredLore.add(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                line.replace("%value%", String.valueOf(getConfig().getInt("economy.egg-instant-value", 5000)))));
        m.setLore(coloredLore);
        m.getPersistentDataContainer().set(eggKey,PersistentDataType.BYTE,(byte)1);
        m.getPersistentDataContainer().set(eggIdKey,PersistentDataType.STRING,UUID.randomUUID().toString());
        item.setItemMeta(m);return item;
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void onEggPlace(BlockPlaceEvent e) {
        if(isEgg(e.getItemInHand())){e.setCancelled(true);e.getPlayer().sendMessage("§cЯйцо TrippleMine нельзя размещать как блок. Положи его в сундук мира world.");}
    }
    private boolean isAllowedChest(Inventory inventory) {
        if (inventory == null || !(inventory.getHolder() instanceof Chest chest)) return false;
        return chest.getWorld().getName().equals(getConfig().getString("egg.allowed-world", "world"));
    }

    private void resetStoredEgg(ItemStack item) {
        if (!isEgg(item)) return;
        String id = eggId(item);
        if (id == null) return;
        if (storedEggs.remove(id) != null) saveEggRecords();
    }

    private void denyEgg(Player player, String reason) {
        player.sendMessage(msg("§c" + reason));
    }

    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onInventoryClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player player)) return;
        Inventory top = e.getView().getTopInventory();
        Inventory clicked = e.getClickedInventory();
        ItemStack current = e.getCurrentItem();
        ItemStack cursor = e.getCursor();
        ItemStack hotbar = e.getHotbarButton() >= 0
                ? player.getInventory().getItem(e.getHotbarButton()) : null;
        boolean touchesEgg = isEgg(current) || isEgg(cursor) || isEgg(hotbar);
        if (!touchesEgg) return;

        boolean permitted = isAllowedChest(top);
        // Egg may only enter the permitted physical chest by normal cursor placement or shift-click.
        boolean insertion = (clicked == top && isEgg(cursor))
                || (clicked != top && isEgg(current) && e.isShiftClick());
        if (insertion) {
            if (!permitted) {
                e.setCancelled(true);
                denyEgg(player, "Яйцо можно хранить только в обычном сундуке мира world.");
                return;
            }
            Bukkit.getScheduler().runTask(this, () -> registerEggs(top, player));
            return;
        }

        // Taking an egg from its registered chest always invalidates the old 7-day timer.
        if (clicked == top && isEgg(current) && permitted) {
            String id = eggId(current);
            EggRecord record = id == null ? null : storedEggs.get(id);
            long minimumMs = Math.max(0L, getConfig().getLong("egg.minimum-removal-hours", 1L)) * 3600000L;
            if (record != null && System.currentTimeMillis() - record.storedAt() < minimumMs) {
                e.setCancelled(true);
                long left = minimumMs - (System.currentTimeMillis() - record.storedAt());
                denyEgg(player, getConfig().getString("messages.egg.removal-locked", "&cЯйцо можно будет забрать через %time%.")
                        .replace("%time%", formatTime(left)));
                return;
            }
            ItemStack moved = current.clone();
            Bukkit.getScheduler().runTask(this, () -> resetStoredEgg(moved));
            return;
        }

        // Prevent hotbar swaps, double-click collection, offhand and all non-chest destinations.
        e.setCancelled(true);
        denyEgg(player, "Особое яйцо нельзя передавать или перемещать в это хранилище. Используй обычный сундук мира world.");
    }

    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onInventoryDrag(InventoryDragEvent e) {
        if (!isEgg(e.getOldCursor())) return;
        Inventory top = e.getView().getTopInventory();
        boolean onlyTop = e.getRawSlots().stream().allMatch(slot -> slot < top.getSize());
        if (!onlyTop || !isAllowedChest(top)) {
            e.setCancelled(true);
            if (e.getWhoClicked() instanceof Player p)
                denyEgg(p, "Яйцо можно класть только в обычный сундук мира world.");
        } else if (e.getWhoClicked() instanceof Player p) {
            Bukkit.getScheduler().runTask(this, () -> registerEggs(top, p));
        }
    }

    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onHopper(InventoryMoveItemEvent e) {
        if (isEgg(e.getItem())) e.setCancelled(true);
    }

    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onEggDrop(PlayerDropItemEvent e) {
        if (isEgg(e.getItemDrop().getItemStack())) {
            e.setCancelled(true);
            denyEgg(e.getPlayer(), "Яйцо нельзя выбрасывать.");
        }
    }

    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onEggPickup(PlayerAttemptPickupItemEvent e) {
        if (isEgg(e.getItem().getItemStack())) {
            e.setCancelled(true);
            denyEgg(e.getPlayer(), "Подбирать выброшенное яйцо запрещено.");
        }
    }

    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onEggSwap(PlayerSwapHandItemsEvent e) {
        if (isEgg(e.getMainHandItem()) || isEgg(e.getOffHandItem())) {
            e.setCancelled(true);
            denyEgg(e.getPlayer(), "Яйцо нельзя переносить во вторую руку.");
        }
    }

    private void registerEggs(Inventory inventory, Player owner) {
        if (!isAllowedChest(inventory) || !(inventory.getHolder() instanceof Chest chest)) return;
        Location location = chest.getBlock().getLocation();
        boolean changed = false;
        for (ItemStack item : inventory.getContents()) {
            if (!isEgg(item)) continue;
            String id = eggId(item);
            if (id == null) continue;
            EggRecord previous = storedEggs.get(id);
            boolean sameChest = previous != null
                    && previous.world().equals(location.getWorld().getName())
                    && previous.x() == location.getBlockX()
                    && previous.y() == location.getBlockY()
                    && previous.z() == location.getBlockZ();
            if (sameChest) continue; // opening/closing or another click must not spam the server

            long now = System.currentTimeMillis();
            storedEggs.put(id, new EggRecord(owner.getUniqueId(), location.getWorld().getName(),
                    location.getBlockX(), location.getBlockY(), location.getBlockZ(), now));
            changed = true;
            String coords = location.getWorld().getName() + " " + location.getBlockX() + ", "
                    + location.getBlockY() + ", " + location.getBlockZ();
            String action = previous == null ? "поместил/переложил яйцо Энда в сундук" : "переложил яйцо Энда в другой сундук";
            Bukkit.broadcastMessage(msg("§d" + owner.getName() + " §f" + action + ". §7Координаты: §e" + coords));
            for (Player online : Bukkit.getOnlinePlayers()) {
                online.playSound(online.getLocation(), org.bukkit.Sound.BLOCK_ANVIL_LAND, 1.0f, 1.0f);
            }
            owner.sendMessage(message("messages.egg.timer-started", Map.of("time",
                    formatTime(getConfig().getLong("egg.storage-days", 7) * 86400000L))));
        }
        if (changed) saveEggRecords();
    }

    private void startEggAnnouncementTask() {
        if (eggAnnouncementTask != null) eggAnnouncementTask.cancel();
        if (!getConfig().getBoolean("egg.announcements.enabled", true)) return;
        long checkSeconds = Math.max(30L, getConfig().getLong("egg.announcements.check-seconds", 60L));
        eggAnnouncementTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            long now = System.currentTimeMillis();
            long interval = Math.max(1L, getConfig().getLong("egg.announcements.interval-hours", 3L)) * 3600000L;
            long total = Math.max(1L, getConfig().getLong("egg.storage-days", 7L)) * 86400000L;
            for (Map.Entry<String, EggRecord> entry : new ArrayList<>(storedEggs.entrySet())) {
                long elapsed = now - entry.getValue().storedAt();
                if (elapsed < interval) continue;
                long step = elapsed / interval;
                long previous = eggAnnouncementSteps.getOrDefault(entry.getKey(), 0L);
                if (step <= previous) continue;
                eggAnnouncementSteps.put(entry.getKey(), step);
                long left = Math.max(0L, total - elapsed);
                EggRecord record = entry.getValue();
                String location = record.world() + " " + record.x() + ", " + record.y() + ", " + record.z();
                Bukkit.broadcastMessage(message("messages.egg.timer-update", Map.of(
                        "player", getStoredEggOwnerName(record), "time", formatTime(left),
                        "location", location, "elapsed", formatTime(elapsed))));
            }
        }, 20L, checkSeconds * 20L);
    }

    private String msg(String text) {
        return "§x§2§C§6§7§5§B§lTrippleMine §8» " + text;
    }

    private void updateDragonBar() {
        EnderDragon dragon = null;
        if (activeDragon != null) {
            Entity entity = Bukkit.getEntity(activeDragon);
            if (entity instanceof EnderDragon d && d.isValid() && !d.isDead()) dragon = d;
        }
        if (dragon == null) {
            if (dragonBar != null) {
                dragonBar.setVisible(false);
                dragonBar.removeAll();
            }
            return;
        }
        double max = dragon.getAttribute(Attribute.MAX_HEALTH) != null
                ? dragon.getAttribute(Attribute.MAX_HEALTH).getValue() : 200.0;
        double hp = Math.max(0.0, dragon.getHealth());
        dragonBar.setTitle("§x§2§C§6§7§5§B§lTrippleMine §8» §fДРАКОН §8| §a"
                + String.format(Locale.US, "%.0f", hp) + "§7/§f"
                + String.format(Locale.US, "%.0f", max) + " §c❤");
        dragonBar.setProgress(Math.max(0.0, Math.min(1.0, hp / max)));
        dragonBar.setVisible(true);
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!dragonBar.getPlayers().contains(online)) dragonBar.addPlayer(online);
        }
        for (Player shown : new ArrayList<>(dragonBar.getPlayers())) {
            if (!shown.isOnline()) dragonBar.removePlayer(shown);
        }
    }

    @EventHandler public void onPlayerJoin(PlayerJoinEvent e) {
        if (dragonBar != null && activeDragon != null) dragonBar.addPlayer(e.getPlayer());
    }

    private void sendTop(CommandSender s){s.sendMessage("§5§lТоп урона:");damage.entrySet().stream().sorted(Map.Entry.<UUID,Double>comparingByValue(Comparator.reverseOrder())).limit(10).forEach(x->s.sendMessage("§d"+names.getOrDefault(x.getKey(),"Unknown")+" §7— §f"+String.format(Locale.US,"%.1f",x.getValue())));}
    private void loadEggRecords(){File f=new File(getDataFolder(),"eggs.yml");if(!f.exists())return;org.bukkit.configuration.file.YamlConfiguration y=org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(f);
        for(String id:y.getKeys(false))try{String path=id+".";storedEggs.put(id,new EggRecord(UUID.fromString(y.getString(path+"owner")),y.getString(path+"world"),y.getInt(path+"x"),y.getInt(path+"y"),y.getInt(path+"z"),y.getLong(path+"stored-at")));}catch(Exception ex){getLogger().warning("Bad egg record "+id);}}
    private void saveEggRecords(){if(!getDataFolder().exists())getDataFolder().mkdirs();org.bukkit.configuration.file.YamlConfiguration y=new org.bukkit.configuration.file.YamlConfiguration();
        storedEggs.forEach((id,r)->{String p=id+".";y.set(p+"owner",r.owner().toString());y.set(p+"world",r.world());y.set(p+"x",r.x());y.set(p+"y",r.y());y.set(p+"z",r.z());y.set(p+"stored-at",r.storedAt());});try{y.save(new File(getDataFolder(),"eggs.yml"));}catch(Exception ex){getLogger().severe("Could not save eggs.yml: "+ex.getMessage());}}
    public int getStoredEggCount() { return storedEggs.size(); }
    public EggRecord getOldestStoredEgg() {
        return storedEggs.values().stream().min(Comparator.comparingLong(EggRecord::storedAt)).orElse(null);
    }
    public String getStoredEggOwnerName(EggRecord record) {
        if (record == null) return "none";
        return Optional.ofNullable(Bukkit.getOfflinePlayer(record.owner()).getName()).orElse("unknown");
    }
    public String message(String path, Map<String, String> placeholders) {
        String text = getConfig().getString("messages." + path, "&c[TrippleDragon] " + path);
        for (Map.Entry<String, String> entry : placeholders.entrySet()) text = text.replace("%" + entry.getKey() + "%", entry.getValue());
        text = org.bukkit.ChatColor.translateAlternateColorCodes('&', text);
        String prefix = org.bukkit.ChatColor.translateAlternateColorCodes('&', getConfig().getString("messages.prefix", "&x&2&C&6&7&5&B&lTrippleMine &8» "));
        return prefix + text;
    }

    public void sendEggOwnersTop(CommandSender sender) {
        Map<UUID, List<EggRecord>> grouped = new HashMap<>();
        for (EggRecord record : storedEggs.values()) grouped.computeIfAbsent(record.owner(), k -> new ArrayList<>()).add(record);
        sender.sendMessage(message("leaderboard.header", Map.of()));
        int limit = Math.max(1, getConfig().getInt("leaderboard.entries", 10));
        List<Map.Entry<UUID, List<EggRecord>>> ranking = grouped.entrySet().stream()
                .sorted((a,b) -> Integer.compare(b.getValue().size(), a.getValue().size())).limit(limit).toList();
        for (int i = 0; i < ranking.size(); i++) {
            Map.Entry<UUID, List<EggRecord>> entry = ranking.get(i);
            String name = Optional.ofNullable(Bukkit.getOfflinePlayer(entry.getKey()).getName()).orElse("unknown");
            EggRecord latest = entry.getValue().stream().max(Comparator.comparingLong(EggRecord::storedAt)).orElse(null);
            String location = latest == null ? "-" : latest.world() + " " + latest.x() + "," + latest.y() + "," + latest.z();
            sender.sendMessage(message("leaderboard.entry", Map.of("rank", String.valueOf(i + 1), "player", name, "count", String.valueOf(entry.getValue().size()), "location", location)));
        }
    }

    public List<Map.Entry<UUID, List<EggRecord>>> getEggOwnerRanking() {
        Map<UUID, List<EggRecord>> grouped = new HashMap<>();
        for (EggRecord record : storedEggs.values()) grouped.computeIfAbsent(record.owner(), k -> new ArrayList<>()).add(record);
        return grouped.entrySet().stream().sorted((a,b) -> Integer.compare(b.getValue().size(), a.getValue().size())).toList();
    }

    public boolean hasPlayerPoints(){return playerPointsApi!=null;}
    public int getPoints(UUID uuid, String name) throws ReflectiveOperationException {
        if (playerPointsApi == null || pointsLook == null) throw new IllegalStateException("PlayerPoints unavailable");
        Object result = pointsLook.getParameterTypes()[0] == UUID.class
                ? pointsLook.invoke(playerPointsApi, uuid) : pointsLook.invoke(playerPointsApi, name);
        return ((Number) result).intValue();
    }
    public boolean givePoints(UUID uuid, String name, int amount) throws ReflectiveOperationException {
        if (playerPointsApi == null || pointsGive == null) throw new IllegalStateException("PlayerPoints unavailable");
        Object result = pointsGive.getParameterTypes()[0] == UUID.class
                ? pointsGive.invoke(playerPointsApi, uuid, amount) : pointsGive.invoke(playerPointsApi, name, amount);
        return result instanceof Boolean b ? b : result == null;
    }
}
