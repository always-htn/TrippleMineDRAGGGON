package net.tripplemine.dragon;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class TrippleDragonExpansion extends PlaceholderExpansion {
    private final TrippleDragonPlugin plugin;
    public TrippleDragonExpansion(TrippleDragonPlugin plugin) { this.plugin = plugin; }
    @Override public @NotNull String getIdentifier() { return "trippledragon"; }
    @Override public @NotNull String getAuthor() { return "TrippleMine"; }
    @Override public @NotNull String getVersion() { return plugin.getPluginMeta().getVersion(); }
    @Override public boolean persist() { return true; }
    @Override public @Nullable String onRequest(org.bukkit.OfflinePlayer player, @NotNull String params) {
        TrippleDragonPlugin.EggRecord egg = plugin.getOldestStoredEgg();
        return switch (params.toLowerCase()) {
            case "egg_count" -> String.valueOf(plugin.getStoredEggCount());
            case "egg_top_name" -> plugin.getStoredEggOwnerName(egg);
            case "egg_top_world" -> egg == null ? "none" : egg.world();
            case "egg_top_x" -> egg == null ? "0" : String.valueOf(egg.x());
            case "egg_top_y" -> egg == null ? "0" : String.valueOf(egg.y());
            case "egg_top_z" -> egg == null ? "0" : String.valueOf(egg.z());
            case "egg_top_location" -> egg == null ? "none" : egg.world() + " " + egg.x() + "," + egg.y() + "," + egg.z();
            default -> ranked(params);
        };
    }

    private String ranked(String params) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("egg_rank_(\\d+)_(name|count|location)").matcher(params.toLowerCase());
        if (!matcher.matches()) return null;
        int rank = Integer.parseInt(matcher.group(1));
        if (rank < 1) return "";
        java.util.List<java.util.Map.Entry<java.util.UUID, java.util.List<TrippleDragonPlugin.EggRecord>>> rows = plugin.getEggOwnerRanking();
        if (rank > rows.size()) return "none";
        var row = rows.get(rank - 1);
        var latest = row.getValue().stream().max(java.util.Comparator.comparingLong(TrippleDragonPlugin.EggRecord::storedAt)).orElse(null);
        return switch (matcher.group(2)) {
            case "name" -> java.util.Optional.ofNullable(org.bukkit.Bukkit.getOfflinePlayer(row.getKey()).getName()).orElse("unknown");
            case "count" -> String.valueOf(row.getValue().size());
            case "location" -> latest == null ? "none" : latest.world() + " " + latest.x() + "," + latest.y() + "," + latest.z();
            default -> null;
        };
    }
}
