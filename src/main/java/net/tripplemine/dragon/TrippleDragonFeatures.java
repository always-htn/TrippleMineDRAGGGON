package net.tripplemine.dragon;

import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.Jukebox;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Optional gameplay systems: music dragon, head rewards and guarded End rotation. */
public final class TrippleDragonFeatures implements Listener {
    private final TrippleDragonPlugin plugin;
    private final NamespacedKey discKey, headKey, musicDragonKey;
    private final Map<UUID, BukkitTask> pendingSummons = new HashMap<>();
    private final Map<UUID, Long> lastEndReset = new HashMap<>();
    private BukkitTask resetTask;
    private boolean resettingEnd = false;

    public TrippleDragonFeatures(TrippleDragonPlugin plugin) {
        this.plugin = plugin;
        discKey = new NamespacedKey(plugin, "music_disc");
        headKey = new NamespacedKey(plugin, "music_dragon_head");
        musicDragonKey = new NamespacedKey(plugin, "music_dragon");
    }

    public void enable() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        registerDiscRecipe();
        scheduleEndReset();
    }

    public void reload() {
        registerDiscRecipe();
        scheduleEndReset();
    }

    public void disable() {
        for (BukkitTask task : pendingSummons.values()) task.cancel();
        pendingSummons.clear();
        if (resetTask != null) resetTask.cancel();
    }

    private void registerDiscRecipe() {
        NamespacedKey recipeKey = new NamespacedKey(plugin, "tripple_music_disc_recipe");
        Bukkit.removeRecipe(recipeKey);
        if (!plugin.getConfig().getBoolean("music-disc.enabled", true)) return;
        Material result = material("music-disc.material", Material.MUSIC_DISC_PIGSTEP);
        ItemStack disc = createDisc();
        ShapedRecipe recipe = new ShapedRecipe(recipeKey, disc);
        List<String> rows = plugin.getConfig().getStringList("music-disc.recipe.shape");
        if (rows.size() != 3) rows = List.of("ABA", "CDC", "ABA");
        recipe.shape(rows.get(0), rows.get(1), rows.get(2));
        var ingredients = plugin.getConfig().getConfigurationSection("music-disc.recipe.ingredients");
        if (ingredients != null) for (String key : ingredients.getKeys(false)) {
            if (key.length() != 1) continue;
            Material mat = Material.matchMaterial(ingredients.getString(key, "AIR"));
            if (mat != null && mat != Material.AIR) recipe.setIngredient(key.charAt(0), mat);
        }
        try { Bukkit.addRecipe(recipe); }
        catch (IllegalStateException ex) { plugin.getLogger().warning("Music disc recipe was not registered: " + ex.getMessage()); }
    }

    private Material material(String path, Material fallback) {
        Material m = Material.matchMaterial(plugin.getConfig().getString(path, fallback.name()));
        return m == null ? fallback : m;
    }

    public ItemStack createDisc() {
        ItemStack item = new ItemStack(material("music-disc.material", Material.MUSIC_DISC_PIGSTEP));
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color(plugin.getConfig().getString("music-disc.display-name", "&5&lПластинка Пробуждения")));
        meta.setLore(colorList(plugin.getConfig().getStringList("music-disc.lore")));
        meta.getPersistentDataContainer().set(discKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createHead() {
        ItemStack item = new ItemStack(Material.DRAGON_HEAD);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color(plugin.getConfig().getString("music-disc.head.display-name", "&5&lГолова музыкального дракона")));
        meta.setLore(colorList(plugin.getConfig().getStringList("music-disc.head.lore")));
        meta.getPersistentDataContainer().set(headKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isDisc(ItemStack item) {
        return item != null && item.hasItemMeta() && item.getItemMeta().getPersistentDataContainer().has(discKey, PersistentDataType.BYTE);
    }
    private boolean isHead(ItemStack item) {
        return item != null && item.hasItemMeta() && item.getItemMeta().getPersistentDataContainer().has(headKey, PersistentDataType.BYTE);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onJukebox(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) return;
        if (event.getClickedBlock().getType() != Material.JUKEBOX || !isDisc(event.getItem())) return;
        event.setCancelled(true);
        Player player = event.getPlayer();
        if (!plugin.getConfig().getBoolean("music-disc.enabled", true)) return;
        Block block = event.getClickedBlock();
        if (pendingSummons.containsKey(block.getWorld().getUID())) {
            player.sendMessage(plugin.message("music.already-playing", Map.of())); return;
        }
        ItemStack hand = event.getItem();
        if (hand != null) {
            if (hand.getAmount() <= 1) player.getInventory().setItemInMainHand(null);
            else hand.setAmount(hand.getAmount() - 1);
        }
        Jukebox jukebox = (Jukebox) block.getState();
        jukebox.setPlaying(material("music-disc.material", Material.MUSIC_DISC_PIGSTEP));
        jukebox.update();
        jukebox.startPlaying();
        Location spawn = block.getLocation().add(0.5, 1.0, 0.5);
        String who = player.getName();
        broadcast("music.started", Map.of("player", who, "x", String.valueOf(block.getX()), "y", String.valueOf(block.getY()), "z", String.valueOf(block.getZ())));
        long delay = Math.max(1, plugin.getConfig().getLong("music-disc.summon-delay-seconds", 180));
        UUID taskKey = block.getWorld().getUID();
        BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            pendingSummons.remove(taskKey);
            World world = Bukkit.getWorld(spawn.getWorld().getUID());
            if (world == null) return;
            EnderDragon dragon = (EnderDragon) world.spawnEntity(spawn, EntityType.ENDER_DRAGON);
            dragon.getPersistentDataContainer().set(musicDragonKey, PersistentDataType.BYTE, (byte) 1);
            dragon.setCustomName(color(plugin.getConfig().getString("music-disc.dragon-name", "&5&lПробуждённый дракон")));
            dragon.setCustomNameVisible(true);
            var attr = dragon.getAttribute(Attribute.MAX_HEALTH);
            double base = attr == null ? 200.0 : attr.getBaseValue();
            double multiplier = Math.max(1.0, plugin.getConfig().getDouble("music-disc.health-multiplier", 3.0));
            if (attr != null) { attr.setBaseValue(base * multiplier); dragon.setHealth(attr.getValue()); }
            broadcast("music.dragon-spawned", Map.of("player", who));
        }, delay);
        pendingSummons.put(taskKey, task);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMusicDragonDamage(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof EnderDragon dragon && dragon.getPersistentDataContainer().has(musicDragonKey, PersistentDataType.BYTE)) {
            event.setDamage(event.getDamage() * Math.max(1.0, plugin.getConfig().getDouble("music-disc.damage-multiplier", 2.0)));
        }
    }

    @EventHandler
    public void onMusicDragonDeath(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof EnderDragon dragon) || !dragon.getPersistentDataContainer().has(musicDragonKey, PersistentDataType.BYTE)) return;
        event.getDrops().clear();
        event.setDroppedExp(0);
        if (plugin.getConfig().getBoolean("music-disc.drops-dragon-head", true)) {
            ItemStack head = createHead();
            Map<Integer, ItemStack> left = dragon.getKiller() == null ? Map.of(0, head) : dragon.getKiller().getInventory().addItem(head);
            if (!left.isEmpty()) dragon.getWorld().dropItemNaturally(dragon.getLocation(), head);
        }
        broadcast("music.dragon-defeated", Map.of("player", dragon.getKiller() == null ? "неизвестный игрок" : dragon.getKiller().getName()));
    }

    public boolean handleCommand(CommandSender sender, String[] args) {
        if (args.length >= 2 && args[0].equalsIgnoreCase("disc") && args[1].equalsIgnoreCase("give")) {
            if (!sender.hasPermission("trippledragon.admin")) { sender.sendMessage(plugin.message("general.no-permission", Map.of())); return true; }
            if (args.length != 3 || Bukkit.getPlayerExact(args[2]) == null) { sender.sendMessage(plugin.message("commands.disc-give-usage", Map.of())); return true; }
            Player target = Bukkit.getPlayerExact(args[2]);
            target.getInventory().addItem(createDisc());
            target.sendMessage(plugin.message("music.disc-received", Map.of()));
            sender.sendMessage(plugin.message("music.disc-given", Map.of("player", target.getName())));
            return true;
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("head") && args[1].equalsIgnoreCase("exchange")) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Players only."); return true; }
            ItemStack found = null;
            for (ItemStack item : player.getInventory().getContents()) if (isHead(item)) { found = item; break; }
            if (found == null) { player.sendMessage(plugin.message("music.no-head", Map.of())); return true; }
            int min = Math.max(0, plugin.getConfig().getInt("economy.dragon-head.min", 500));
            int max = Math.max(min, plugin.getConfig().getInt("economy.dragon-head.max", 1000));
            int reward = min + new Random().nextInt(max - min + 1);
            if (!plugin.hasPlayerPoints()) { player.sendMessage(plugin.message("economy.unavailable", Map.of())); return true; }
            try {
                if (!plugin.givePoints(player.getUniqueId(), player.getName(), reward)) { player.sendMessage(plugin.message("economy.failed", Map.of())); return true; }
                if (found.getAmount() <= 1) found.setAmount(0); else found.setAmount(found.getAmount() - 1);
                player.sendMessage(plugin.message("music.head-exchanged", Map.of("amount", String.valueOf(reward))));
            } catch (Exception ex) { plugin.getLogger().severe("Head exchange failed: " + ex); player.sendMessage(plugin.message("economy.failed", Map.of())); }
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("eggs-top")) { plugin.sendEggOwnersTop(sender); return true; }
        if (args.length >= 1 && args[0].equalsIgnoreCase("endreset")) {
            if (!sender.hasPermission("trippledragon.admin")) { sender.sendMessage(plugin.message("general.no-permission", Map.of())); return true; }
            if (args.length == 2 && args[1].equalsIgnoreCase("now")) { resetEnd(sender); return true; }
            sender.sendMessage(plugin.message("commands.endreset-usage", Map.of())); return true;
        }
        return false;
    }

    private void scheduleEndReset() {
        if (!plugin.getConfig().getBoolean("end-reset.enabled", false)) return;
        if (resetTask != null) resetTask.cancel();
        resetTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            LocalDateTime now = LocalDateTime.now();
            List<Integer> days = plugin.getConfig().getIntegerList("end-reset.days");
            if (!days.contains(now.getDayOfMonth())) return;
            LocalTime target = LocalTime.parse(plugin.getConfig().getString("end-reset.time", "04:00"));
            if (now.toLocalTime().isBefore(target)) return;
            String key = now.toLocalDate().toString();
            if (plugin.getConfig().getString("end-reset.last-run", "").equals(key)) return;
            plugin.getConfig().set("end-reset.last-run", key);
            plugin.saveConfig();
            resetEnd(Bukkit.getConsoleSender());
        }, 20L, 1200L);
    }

    private void resetEnd(CommandSender sender) {
        String worldName = plugin.getConfig().getString("dragon-event.world", "world_the_end");
        World old = Bukkit.getWorld(worldName);
        if (old == null || old.getEnvironment() != World.Environment.THE_END) { sender.sendMessage(plugin.message("end-reset.world-missing", Map.of())); return; }
        resettingEnd = true;
        broadcast("end-reset.started", Map.of());
        World safeWorld = Bukkit.getWorld(plugin.getConfig().getString("settings.normal-world", "world"));
        Location evacuation = safeWorld == null ? Bukkit.getWorlds().get(0).getSpawnLocation() : safeWorld.getSpawnLocation();
        for (Player player : new ArrayList<>(old.getPlayers())) player.teleport(evacuation);
        Bukkit.getScheduler().runTaskLater(plugin, () -> performEndSwap(worldName, sender), 40L);
    }

    private void performEndSwap(String worldName, CommandSender sender) {
        World old = Bukkit.getWorld(worldName);
        if (old == null) return;
        Path oldFolder = old.getWorldFolder().toPath();
        Path parent = oldFolder.getParent();
        String suffix = Long.toString(System.currentTimeMillis());
        Path tempFolder = parent.resolve(worldName + "_tripple_new");
        Path backupFolder = parent.resolve(worldName + "_backup_" + suffix);
        World temp = Bukkit.getWorld(worldName + "_tripple_new");
        try {
            if (temp == null) {
                temp = new WorldCreator(worldName + "_tripple_new").environment(World.Environment.THE_END)
                        .seed(new Random().nextLong()).createWorld();
            }
            if (temp == null) throw new IOException("Could not generate replacement End");
            if (!Bukkit.unloadWorld(temp, false)) throw new IOException("Could not unload generated replacement End");
            if (!Bukkit.unloadWorld(old, false)) throw new IOException("Could not unload old End");
            movePath(oldFolder, backupFolder);
            try {
                movePath(tempFolder, oldFolder);
            } catch (Exception moveNew) {
                movePath(backupFolder, oldFolder);
                throw moveNew;
            }
            World replacement = new WorldCreator(worldName).environment(World.Environment.THE_END).createWorld();
            if (replacement == null) throw new IOException("Could not load replacement End");
            if (replacement.getEntitiesByClass(EnderDragon.class).isEmpty()) replacement.spawnEntity(replacement.getSpawnLocation().clone().add(0, 70, 0), EntityType.ENDER_DRAGON);
            resettingEnd = false;
            broadcast("end-reset.completed", Map.of("backup", backupFolder.getFileName().toString()));
            sender.sendMessage(plugin.message("end-reset.completed-admin", Map.of("backup", backupFolder.toString())));
        } catch (Exception ex) {
            plugin.getLogger().severe("End reset failed: " + ex.getMessage());
            try {
                World broken = Bukkit.getWorld(worldName);
                if (broken != null) Bukkit.unloadWorld(broken, false);
                if (Files.exists(backupFolder)) {
                    if (Files.exists(oldFolder)) {
                        Path failedFolder = parent.resolve(worldName + "_failed_" + suffix);
                        movePath(oldFolder, failedFolder);
                    }
                    movePath(backupFolder, oldFolder);
                }
                Bukkit.createWorld(new WorldCreator(worldName).environment(World.Environment.THE_END));
            } catch (Exception restore) { plugin.getLogger().severe("CRITICAL: End restore failed: " + restore.getMessage()); }
            resettingEnd = false;
            sender.sendMessage(plugin.message("end-reset.failed", Map.of("error", ex.getMessage() == null ? "unknown" : ex.getMessage())));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPortalDuringReset(PlayerPortalEvent event) {
        if (resettingEnd && event.getTo() != null && event.getTo().getWorld() != null
                && event.getTo().getWorld().getEnvironment() == World.Environment.THE_END) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(plugin.message("end-reset.portal-blocked", Map.of()));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void protectCustomHead(BlockPlaceEvent event) {
        if (isHead(event.getItemInHand())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(plugin.message("music.head-place-blocked", Map.of()));
        }
    }

    private void movePath(Path from, Path to) throws IOException {
        try { Files.move(from, to, StandardCopyOption.ATOMIC_MOVE); }
        catch (AtomicMoveNotSupportedException ex) { Files.move(from, to); }
    }

    private void broadcast(String key, Map<String, String> placeholders) { Bukkit.broadcastMessage(plugin.message(key, placeholders)); }
    private String color(String text) { return ChatColor.translateAlternateColorCodes('&', text == null ? "" : text); }
    private List<String> colorList(List<String> lines) { List<String> out = new ArrayList<>(); for (String line : lines) out.add(color(line)); return out; }
}
