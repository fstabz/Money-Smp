package com.moneysmp;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class MoneySMP extends JavaPlugin implements Listener {

    static class Team {
        final String name;
        String color = "&f";
        final Set<UUID> members = new LinkedHashSet<>();
        String world;
        double bx, by, bz;
        boolean hasBase;

        Team(String name) { this.name = name; }
        String display() { return color + name + "&r"; }
        String key() { return name.toLowerCase(); }
    }

    private final Map<UUID, Double> balances = new HashMap<>();
    private final Map<String, Team> teams = new LinkedHashMap<>();
    private final Map<UUID, String> playerTeam = new HashMap<>();
    private final Set<String> looted = new HashSet<>();
    private boolean eventActive = false;
    private int remainingMinutes = 0;
    private File dataFile;
    private final Set<String> sideEntries = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        dataFile = new File(getDataFolder(), "data.yml");
        loadData();
        Bukkit.getPluginManager().registerEvents(this, this);
        // autosave every 5 minutes (sync, so no thread issues)
        Bukkit.getScheduler().runTaskTimer(this, this::saveData, 6000L, 6000L);
        // event clock, ticks once a minute
        Bukkit.getScheduler().runTaskTimer(this, this::eventTick, 1200L, 1200L);
        // clear any leftover sidebar from a previous run, then refresh displays every second
        Objective oldSide = Bukkit.getScoreboardManager().getMainScoreboard().getObjective("msmp_side");
        if (oldSide != null) oldSide.unregister();
        Bukkit.getScheduler().runTaskTimer(this, this::updateDisplays, 40L, 20L);
        getLogger().info("MoneySMP enabled.");
    }

    @Override
    public void onDisable() {
        saveData();
        Objective side = Bukkit.getScoreboardManager().getMainScoreboard().getObjective("msmp_side");
        if (side != null) side.unregister();
    }

    // ---------- Data ----------

    private void loadData() {
        if (!dataFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);

        ConfigurationSection bs = y.getConfigurationSection("balances");
        if (bs != null) {
            for (String k : bs.getKeys(false)) {
                try {
                    balances.put(UUID.fromString(k), y.getDouble("balances." + k));
                } catch (IllegalArgumentException ignored) {}
            }
        }

        ConfigurationSection ts = y.getConfigurationSection("teams");
        if (ts != null) {
            for (String k : ts.getKeys(false)) {
                Team t = new Team(y.getString("teams." + k + ".name", k));
                t.color = y.getString("teams." + k + ".color", "&f");
                for (String m : y.getStringList("teams." + k + ".members")) {
                    try {
                        UUID id = UUID.fromString(m);
                        t.members.add(id);
                        playerTeam.put(id, t.key());
                    } catch (IllegalArgumentException ignored) {}
                }
                if (y.contains("teams." + k + ".base.world")) {
                    t.hasBase = true;
                    t.world = y.getString("teams." + k + ".base.world");
                    t.bx = y.getDouble("teams." + k + ".base.x");
                    t.by = y.getDouble("teams." + k + ".base.y");
                    t.bz = y.getDouble("teams." + k + ".base.z");
                }
                teams.put(t.key(), t);
            }
        }

        eventActive = y.getBoolean("event.active", false);
        remainingMinutes = y.getInt("event.remaining", 0);
        looted.addAll(y.getStringList("event.looted"));
    }

    private void saveData() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<UUID, Double> e : balances.entrySet()) {
            y.set("balances." + e.getKey(), e.getValue());
        }
        for (Team t : teams.values()) {
            String p = "teams." + t.key();
            y.set(p + ".name", t.name);
            y.set(p + ".color", t.color);
            List<String> ms = new ArrayList<>();
            for (UUID id : t.members) ms.add(id.toString());
            y.set(p + ".members", ms);
            if (t.hasBase) {
                y.set(p + ".base.world", t.world);
                y.set(p + ".base.x", t.bx);
                y.set(p + ".base.y", t.by);
                y.set(p + ".base.z", t.bz);
            }
        }
        y.set("event.active", eventActive);
        y.set("event.remaining", remainingMinutes);
        y.set("event.looted", new ArrayList<>(looted));
        try {
            getDataFolder().mkdirs();
            y.save(dataFile);
        } catch (IOException ex) {
            getLogger().severe("Could not save data.yml: " + ex.getMessage());
        }
    }

    // ---------- Helpers ----------

    private double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    public double getBalance(UUID id) {
        return balances.getOrDefault(id, getConfig().getDouble("starting-balance", 0.0));
    }

    public void setBalance(UUID id, double amount) {
        balances.put(id, round(Math.max(0, amount)));
    }

    public void addBalance(UUID id, double amount) {
        setBalance(id, getBalance(id) + amount);
    }

    private String fmt(double amount) {
        return getConfig().getString("currency-symbol", "$") + String.format("%,.2f", amount);
    }

    private Component color(String s) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s);
    }

    private void msg(CommandSender to, String text) {
        to.sendMessage(color(getConfig().getString("messages.prefix", "") + text));
    }

    private void msgKey(CommandSender to, String key) {
        msg(to, getConfig().getString("messages." + key, key));
    }

    private void broadcast(String text) {
        Bukkit.broadcast(color(getConfig().getString("messages.prefix", "") + text));
    }

    private Double parseAmount(String s) {
        try {
            double d = Double.parseDouble(s);
            if (Double.isNaN(d) || Double.isInfinite(d) || d <= 0) return null;
            return round(d);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private boolean canEarn() {
        return !getConfig().getBoolean("event.require-active-event", true) || eventActive;
    }

    private double teamTotal(Team t) {
        double sum = 0;
        for (UUID id : t.members) sum += getBalance(id);
        return round(sum);
    }

    private List<Team> sortedTeams() {
        List<Team> list = new ArrayList<>(teams.values());
        list.sort((a, b) -> Double.compare(teamTotal(b), teamTotal(a)));
        return list;
    }

    private String nameOf(UUID id) {
        String n = Bukkit.getOfflinePlayer(id).getName();
        return n == null ? "Unknown" : n;
    }

    private Team baseAt(Location loc) {
        double r = getConfig().getDouble("raiding.base-radius", 40);
        for (Team t : teams.values()) {
            if (!t.hasBase || loc.getWorld() == null || !loc.getWorld().getName().equals(t.world)) continue;
            World w = loc.getWorld();
            if (new Location(w, t.bx, t.by, t.bz).distanceSquared(loc) <= r * r) return t;
        }
        return null;
    }

    // ---------- Event clock ----------

    private void eventTick() {
        if (!eventActive) return;
        remainingMinutes--;
        if (remainingMinutes <= 0) {
            endEvent();
            return;
        }
        if (remainingMinutes == 60 || remainingMinutes == 30 || remainingMinutes == 10
                || remainingMinutes == 5 || remainingMinutes == 1) {
            broadcast("&e" + remainingMinutes + " minute(s) left in Money SMP!");
        }
    }

    private void startEvent(int minutes) {
        if (getConfig().getBoolean("event.reset-balances-on-start", true)) {
            double start = getConfig().getDouble("starting-balance", 0.0);
            for (UUID id : new ArrayList<>(balances.keySet())) setBalance(id, start);
        }
        looted.clear();
        remainingMinutes = minutes;
        eventActive = true;
        broadcast("&a&lMoney SMP has started! &7Earn money for your team. Time: &e" + minutes + " minutes");
        saveData();
    }

    private void endEvent() {
        eventActive = false;
        remainingMinutes = 0;
        broadcast("&6&lMoney SMP has ended!");
        List<Team> sorted = sortedTeams();
        if (!sorted.isEmpty()) {
            broadcast("&eWinner: " + sorted.get(0).display() + " &7with &a" + fmt(teamTotal(sorted.get(0))));
            int i = 1;
            for (Team t : sorted) {
                Bukkit.broadcast(color("&e" + i + ". " + t.display() + " &7- &a" + fmt(teamTotal(t))));
                i++;
            }
        }
        UUID top = null;
        double best = -1;
        for (Map.Entry<UUID, Double> e : balances.entrySet()) {
            if (e.getValue() > best) { best = e.getValue(); top = e.getKey(); }
        }
        if (top != null) broadcast("&eTop player: &f" + nameOf(top) + " &7with &a" + fmt(best));
        saveData();
    }

    // ---------- Events ----------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        if (!balances.containsKey(id)) {
            setBalance(id, getConfig().getDouble("starting-balance", 0.0));
        }
        refreshTeams();
    }

    @EventHandler
    public void onMobKill(EntityDeathEvent e) {
        if (e.getEntity() instanceof Player || !canEarn()) return;
        Player killer = e.getEntity().getKiller();
        if (killer == null) return;
        double reward = getConfig().getDouble("mob-rewards." + e.getEntityType().name(), 0);
        if (reward <= 0) return;
        addBalance(killer.getUniqueId(), reward);
        killer.sendActionBar(color("&a+" + fmt(reward)));
    }

    @EventHandler
    public void onPlayerKill(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        Player killer = victim.getKiller();
        double pct = getConfig().getDouble("pvp-steal-percent", 0);
        if (killer == null || killer.equals(victim) || pct <= 0 || !canEarn()) return;
        String kt = playerTeam.get(killer.getUniqueId());
        String vt = playerTeam.get(victim.getUniqueId());
        if (kt != null && kt.equals(vt)) return; // no stealing from teammates
        double stolen = round(getBalance(victim.getUniqueId()) * (pct / 100.0));
        if (stolen <= 0) return;
        addBalance(victim.getUniqueId(), -stolen);
        addBalance(killer.getUniqueId(), stolen);
        msg(killer, "&aYou eliminated " + victim.getName() + " and took &e" + fmt(stolen) + "&a!");
        msg(victim, "&c" + killer.getName() + " eliminated you and took &e" + fmt(stolen) + "&c.");
    }

    @EventHandler
    public void onRaid(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        Block b = e.getClickedBlock();
        if (b == null || !canEarn()) return;
        Player p = e.getPlayer();
        String myTeam = playerTeam.get(p.getUniqueId());
        if (myTeam == null) return;
        double reward = getConfig().getDouble("raiding.chest-reward", 0);
        if (reward <= 0 || !(b.getState() instanceof Container)) return;
        String key = b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
        if (looted.contains(key)) return;
        Team base = baseAt(b.getLocation());
        if (base == null || base.key().equals(myTeam)) return;
        looted.add(key);
        addBalance(p.getUniqueId(), reward);
        msg(p, "&aRaided a chest in " + base.display() + "&a's base! &e+" + fmt(reward));
        broadcast("&c" + p.getName() + " is raiding " + base.display() + "&c's base!");
    }

    // ---------- Commands ----------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        switch (cmd.getName().toLowerCase()) {
            case "balance" -> doBalance(sender, args);
            case "pay" -> doPay(sender, args);
            case "baltop" -> doBaltop(sender);
            case "sell" -> doSell(sender, args);
            case "eco" -> doEco(sender, args);
            case "msmp" -> doAdmin(sender, args);
            case "team" -> doTeam(sender);
            case "standings" -> doStandings(sender);
        }
        return true;
    }

    private void doBalance(CommandSender sender, String[] args) {
        if (args.length > 0) {
            if (!sender.hasPermission("moneysmp.balance.others")) { msgKey(sender, "no-permission"); return; }
            OfflinePlayer t = Bukkit.getOfflinePlayerIfCached(args[0]);
            if (t == null) { msgKey(sender, "player-not-found"); return; }
            msg(sender, "&e" + args[0] + "&7's balance: &a" + fmt(getBalance(t.getUniqueId())));
            return;
        }
        if (!(sender instanceof Player p)) { msg(sender, "&cUsage: /balance <player>"); return; }
        msg(p, "&7Balance: &a" + fmt(getBalance(p.getUniqueId())));
    }

    private void doPay(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) { msg(sender, "&cPlayers only."); return; }
        if (args.length < 2) { msg(p, "&cUsage: /pay <player> <amount>"); return; }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) { msgKey(p, "player-not-found"); return; }
        if (target.equals(p)) { msg(p, "&cYou can't pay yourself."); return; }
        Double amt = parseAmount(args[1]);
        if (amt == null) { msgKey(p, "invalid-amount"); return; }
        if (getBalance(p.getUniqueId()) < amt) { msgKey(p, "not-enough"); return; }
        addBalance(p.getUniqueId(), -amt);
        addBalance(target.getUniqueId(), amt);
        msg(p, "&7You paid &e" + target.getName() + " &a" + fmt(amt));
        msg(target, "&e" + p.getName() + " &7paid you &a" + fmt(amt));
    }

    private void doBaltop(CommandSender sender) {
        List<Map.Entry<UUID, Double>> list = new ArrayList<>(balances.entrySet());
        list.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        msg(sender, "&6Top players:");
        int i = 1;
        for (Map.Entry<UUID, Double> e : list) {
            if (i > 10) break;
            sender.sendMessage(color("&e" + i + ". &f" + nameOf(e.getKey()) + " &7- &a" + fmt(e.getValue())));
            i++;
        }
    }

    private void doSell(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) { msg(sender, "&cPlayers only."); return; }
        if (args.length < 1) { msg(p, "&cUsage: /sell <hand|all>"); return; }
        if (!canEarn()) { msg(p, "&cNo event is running right now."); return; }
        PlayerInventory inv = p.getInventory();
        double total = 0;
        int count = 0;

        if (args[0].equalsIgnoreCase("hand")) {
            ItemStack item = inv.getItemInMainHand();
            double price = priceOf(item);
            if (price <= 0) { msg(p, "&cThat item can't be sold."); return; }
            total = price * item.getAmount();
            count = item.getAmount();
            inv.setItemInMainHand(null);
        } else if (args[0].equalsIgnoreCase("all")) {
            ItemStack[] contents = inv.getStorageContents();
            for (int i = 0; i < contents.length; i++) {
                ItemStack item = contents[i];
                double price = priceOf(item);
                if (price <= 0) continue;
                total += price * item.getAmount();
                count += item.getAmount();
                contents[i] = null;
            }
            inv.setStorageContents(contents);
        } else {
            msg(p, "&cUsage: /sell <hand|all>");
            return;
        }

        if (count == 0) { msg(p, "&cNothing to sell."); return; }
        total = round(total);
        addBalance(p.getUniqueId(), total);
        msg(p, "&7Sold &e" + count + " &7items for &a" + fmt(total));
    }

    private double priceOf(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) return 0;
        return getConfig().getDouble("sell-prices." + item.getType().name(), 0);
    }

    private void doEco(CommandSender sender, String[] args) {
        if (!sender.hasPermission("moneysmp.admin")) { msgKey(sender, "no-permission"); return; }
        if (args.length < 3) { msg(sender, "&cUsage: /eco <give|take|set> <player> <amount>"); return; }
        OfflinePlayer t = Bukkit.getOfflinePlayerIfCached(args[1]);
        if (t == null) { msgKey(sender, "player-not-found"); return; }
        Double amt = parseAmount(args[2]);
        if (amt == null && !(args[0].equalsIgnoreCase("set") && args[2].equals("0"))) {
            msgKey(sender, "invalid-amount"); return;
        }
        double a = amt == null ? 0 : amt;
        switch (args[0].toLowerCase()) {
            case "give" -> addBalance(t.getUniqueId(), a);
            case "take" -> addBalance(t.getUniqueId(), -a);
            case "set" -> setBalance(t.getUniqueId(), a);
            default -> { msg(sender, "&cUsage: /eco <give|take|set> <player> <amount>"); return; }
        }
        msg(sender, "&e" + args[1] + "&7's balance is now &a" + fmt(getBalance(t.getUniqueId())));
    }

    private void doTeam(CommandSender sender) {
        if (!(sender instanceof Player p)) { msg(sender, "&cPlayers only."); return; }
        Team t = teams.get(playerTeam.get(p.getUniqueId()));
        if (t == null) { msg(p, "&cYou're not on a team."); return; }
        msg(p, t.display() + " &7- total &a" + fmt(teamTotal(t)));
        for (UUID id : t.members) {
            p.sendMessage(color("&7 - &f" + nameOf(id) + " &7(&a" + fmt(getBalance(id)) + "&7)"));
        }
    }

    private void doStandings(CommandSender sender) {
        List<Team> sorted = sortedTeams();
        if (sorted.isEmpty()) { msg(sender, "&cNo teams yet."); return; }
        msg(sender, "&6Team standings:" + (eventActive ? " &7(" + remainingMinutes + " min left)" : ""));
        int i = 1;
        for (Team t : sorted) {
            sender.sendMessage(color("&e" + i + ". " + t.display() + " &7- &a" + fmt(teamTotal(t))));
            i++;
        }
    }

    private void showHelp(CommandSender sender) {
        sender.sendMessage(color("&6&l--- MoneySMP commands ---"));
        sender.sendMessage(color("&e/balance [player] &7- check a balance (/bal, /money)"));
        sender.sendMessage(color("&e/pay <player> <amount> &7- send money"));
        sender.sendMessage(color("&e/baltop &7- richest players"));
        sender.sendMessage(color("&e/sell <hand|all> &7- sell items during an event"));
        sender.sendMessage(color("&e/team &7- view your team"));
        sender.sendMessage(color("&e/standings &7- team standings"));
        if (sender.hasPermission("moneysmp.admin")) {
            sender.sendMessage(color("&c--- Admin ---"));
            sender.sendMessage(color("&e/msmp team create <name> [&colour] &7- make a team"));
            sender.sendMessage(color("&e/msmp team color <team> <colour> &7- red, blue, green, &c ..."));
            sender.sendMessage(color("&e/msmp team add <team> <player> &7- add a player"));
            sender.sendMessage(color("&e/msmp team remove <player> &7- remove a player"));
            sender.sendMessage(color("&e/msmp team delete <team> &7- delete a team"));
            sender.sendMessage(color("&e/msmp team list &7- list teams"));
            sender.sendMessage(color("&e/msmp setbase <team> &7- set base where you stand"));
            sender.sendMessage(color("&e/msmp start [minutes] &7- start the event"));
            sender.sendMessage(color("&e/msmp stop &7- end the event"));
            sender.sendMessage(color("&e/msmp reward <player|team> <name> <amount>"));
            sender.sendMessage(color("&e/msmp status &7- event status"));
            sender.sendMessage(color("&e/eco <give|take|set> <player> <amount>"));
        }
    }

    private void doAdmin(CommandSender sender, String[] a) {
        if (a.length == 0 || a[0].equalsIgnoreCase("help")) {
            showHelp(sender);
            return;
        }
        if (!sender.hasPermission("moneysmp.admin")) { msgKey(sender, "no-permission"); return; }
        switch (a[0].toLowerCase()) {
            case "team" -> {
                adminTeam(sender, a);
                refreshTeams();
            }
            case "setbase" -> {
                if (!(sender instanceof Player p)) { msg(sender, "&cPlayers only."); return; }
                if (a.length < 2) { msg(p, "&cUsage: /msmp setbase <team>"); return; }
                Team t = teams.get(a[1].toLowerCase());
                if (t == null) { msg(p, "&cTeam not found."); return; }
                Location l = p.getLocation();
                t.hasBase = true;
                t.world = l.getWorld().getName();
                t.bx = l.getX();
                t.by = l.getY();
                t.bz = l.getZ();
                msg(p, "&aBase for " + t.display() + "&a set here.");
            }
            case "start" -> {
                int minutes = getConfig().getInt("event.duration-minutes", 7200);
                if (a.length > 1) {
                    try { minutes = Integer.parseInt(a[1]); } catch (NumberFormatException e) { msgKey(sender, "invalid-amount"); return; }
                }
                if (minutes <= 0) { msgKey(sender, "invalid-amount"); return; }
                startEvent(minutes);
            }
            case "stop" -> {
                if (!eventActive) { msg(sender, "&cNo event is running."); return; }
                endEvent();
            }
            case "reward" -> {
                if (a.length < 4) { msg(sender, "&cUsage: /msmp reward <player|team> <name> <amount>"); return; }
                Double amt = parseAmount(a[3]);
                if (amt == null) { msgKey(sender, "invalid-amount"); return; }
                if (a[1].equalsIgnoreCase("team")) {
                    Team t = teams.get(a[2].toLowerCase());
                    if (t == null) { msg(sender, "&cTeam not found."); return; }
                    for (UUID id : t.members) addBalance(id, amt);
                    broadcast(t.display() + " &7won &a" + fmt(amt) + " &7per member!");
                } else if (a[1].equalsIgnoreCase("player")) {
                    OfflinePlayer o = Bukkit.getOfflinePlayerIfCached(a[2]);
                    if (o == null) { msgKey(sender, "player-not-found"); return; }
                    addBalance(o.getUniqueId(), amt);
                    broadcast("&f" + a[2] + " &7won &a" + fmt(amt) + "&7!");
                } else {
                    msg(sender, "&cUsage: /msmp reward <player|team> <name> <amount>");
                }
            }
            case "status" -> {
                msg(sender, "&7Event: " + (eventActive ? "&aRUNNING &7(" + remainingMinutes + " min left)" : "&cNOT RUNNING"));
                doStandings(sender);
            }
            default -> msg(sender, "&cUnknown subcommand.");
        }
    }

    private void adminTeam(CommandSender sender, String[] a) {
        if (a.length < 2) {
            msg(sender, "&cUsage: /msmp team <create <name> [&color]|delete <name>|add <name> <player>|remove <player>|list>");
            return;
        }
        switch (a[1].toLowerCase()) {
            case "create" -> {
                if (a.length < 3) { msg(sender, "&cUsage: /msmp team create <name> [colorcode e.g. &c]"); return; }
                if (teams.size() >= getConfig().getInt("teams.max-teams", 6)) { msg(sender, "&cMax teams reached."); return; }
                Team t = new Team(a[2]);
                if (teams.containsKey(t.key())) { msg(sender, "&cThat team already exists."); return; }
                if (a.length > 3) {
                    String c = parseColor(a[3]);
                    if (c == null) { msg(sender, "&cUnknown colour. Use a code like &c or a name like red, blue, green."); return; }
                    t.color = c;
                }
                teams.put(t.key(), t);
                msg(sender, "&aCreated team " + t.display());
            }
            case "delete" -> {
                if (a.length < 3) { msg(sender, "&cUsage: /msmp team delete <name>"); return; }
                Team t = teams.remove(a[2].toLowerCase());
                if (t == null) { msg(sender, "&cTeam not found."); return; }
                for (UUID id : t.members) playerTeam.remove(id);
                msg(sender, "&aDeleted team " + t.name);
            }
            case "add" -> {
                if (a.length < 4) { msg(sender, "&cUsage: /msmp team add <name> <player>"); return; }
                Team t = teams.get(a[2].toLowerCase());
                if (t == null) { msg(sender, "&cTeam not found."); return; }
                OfflinePlayer o = Bukkit.getOfflinePlayerIfCached(a[3]);
                if (o == null) { msgKey(sender, "player-not-found"); return; }
                if (playerTeam.containsKey(o.getUniqueId())) { msg(sender, "&cThat player is already on a team."); return; }
                if (t.members.size() >= getConfig().getInt("teams.team-size", 6)) { msg(sender, "&cTeam is full."); return; }
                t.members.add(o.getUniqueId());
                playerTeam.put(o.getUniqueId(), t.key());
                msg(sender, "&aAdded " + a[3] + " to " + t.display());
            }
            case "remove" -> {
                if (a.length < 3) { msg(sender, "&cUsage: /msmp team remove <player>"); return; }
                OfflinePlayer o = Bukkit.getOfflinePlayerIfCached(a[2]);
                if (o == null) { msgKey(sender, "player-not-found"); return; }
                String key = playerTeam.remove(o.getUniqueId());
                if (key == null) { msg(sender, "&cThat player isn't on a team."); return; }
                teams.get(key).members.remove(o.getUniqueId());
                msg(sender, "&aRemoved " + a[2] + " from their team.");
            }
            case "color", "colour" -> {
                if (a.length < 4) { msg(sender, "&cUsage: /msmp team color <team> <colour>  (e.g. red, blue, green, or &c)"); return; }
                Team t = teams.get(a[2].toLowerCase());
                if (t == null) { msg(sender, "&cTeam not found."); return; }
                String c = parseColor(a[3]);
                if (c == null) { msg(sender, "&cUnknown colour. Use a code like &c or a name like red, blue, green."); return; }
                t.color = c;
                msg(sender, "&aTeam colour updated: " + t.display());
            }
            case "list" -> {
                if (teams.isEmpty()) { msg(sender, "&cNo teams yet."); return; }
                for (Team t : teams.values()) {
                    List<String> names = new ArrayList<>();
                    for (UUID id : t.members) names.add(nameOf(id));
                    sender.sendMessage(color(t.display() + " &7(" + t.members.size() + "): &f" + String.join(", ", names)));
                }
            }
            default -> msg(sender, "&cUnknown team subcommand.");
        }
    }

    // ---------- Displays: tab list, name colours, action bar, sidebar ----------

    private NamedTextColor namedColor(String code) {
        char c = (code != null && code.length() >= 2) ? Character.toLowerCase(code.charAt(1)) : 'f';
        return switch (c) {
            case '0' -> NamedTextColor.BLACK;
            case '1' -> NamedTextColor.DARK_BLUE;
            case '2' -> NamedTextColor.DARK_GREEN;
            case '3' -> NamedTextColor.DARK_AQUA;
            case '4' -> NamedTextColor.DARK_RED;
            case '5' -> NamedTextColor.DARK_PURPLE;
            case '6' -> NamedTextColor.GOLD;
            case '7' -> NamedTextColor.GRAY;
            case '8' -> NamedTextColor.DARK_GRAY;
            case '9' -> NamedTextColor.BLUE;
            case 'a' -> NamedTextColor.GREEN;
            case 'b' -> NamedTextColor.AQUA;
            case 'c' -> NamedTextColor.RED;
            case 'd' -> NamedTextColor.LIGHT_PURPLE;
            case 'e' -> NamedTextColor.YELLOW;
            default -> NamedTextColor.WHITE;
        };
    }

    private String parseColor(String s) {
        if (s.length() == 2 && s.startsWith("&")) return s.toLowerCase();
        return switch (s.toLowerCase()) {
            case "black" -> "&0";
            case "darkblue" -> "&1";
            case "darkgreen" -> "&2";
            case "darkaqua", "cyan" -> "&3";
            case "darkred" -> "&4";
            case "purple" -> "&5";
            case "gold", "orange" -> "&6";
            case "gray", "grey" -> "&7";
            case "darkgray", "darkgrey" -> "&8";
            case "blue" -> "&9";
            case "green", "lime" -> "&a";
            case "aqua" -> "&b";
            case "red" -> "&c";
            case "pink" -> "&d";
            case "yellow" -> "&e";
            case "white" -> "&f";
            default -> null;
        };
    }

    private String formatTime(int minutes) {
        int d = minutes / 1440;
        int h = (minutes % 1440) / 60;
        int m = minutes % 60;
        return (d > 0 ? d + "d " : "") + h + "h " + m + "m";
    }

    /** Puts every team member on a scoreboard team so their name is coloured and has an icon in tab and above their head. */
    private void refreshTeams() {
        if (!getConfig().getBoolean("display.team-colors", true)) return;
        Scoreboard sb = Bukkit.getScoreboardManager().getMainScoreboard();
        String icon = getConfig().getString("display.team-icon", "\u25A0");
        Set<String> wanted = new HashSet<>();

        for (Team t : teams.values()) {
            String sbName = "msmp_" + Math.abs(t.key().hashCode());
            wanted.add(sbName);
            org.bukkit.scoreboard.Team st = sb.getTeam(sbName);
            if (st == null) st = sb.registerNewTeam(sbName);
            st.prefix(color(t.color + icon + " "));
            st.color(namedColor(t.color));

            Set<String> names = new HashSet<>();
            for (UUID memberId : t.members) {
                String n = Bukkit.getOfflinePlayer(memberId).getName();
                if (n != null) names.add(n);
            }
            for (String n : names) {
                if (!st.hasEntry(n)) st.addEntry(n);
            }
            for (String e : new ArrayList<>(st.getEntries())) {
                if (!names.contains(e)) st.removeEntry(e);
            }
        }

        for (org.bukkit.scoreboard.Team st : new ArrayList<>(sb.getTeams())) {
            if (st.getName().startsWith("msmp_") && !wanted.contains(st.getName())) st.unregister();
        }
    }

    private void updateSidebar() {
        Scoreboard sb = Bukkit.getScoreboardManager().getMainScoreboard();
        Objective o = sb.getObjective("msmp_side");
        if (!getConfig().getBoolean("display.sidebar", true) || teams.isEmpty()) {
            if (o != null) o.unregister();
            sideEntries.clear();
            return;
        }
        if (o == null) {
            o = sb.registerNewObjective("msmp_side", Criteria.DUMMY, color("&6&lMONEY SMP"));
            o.setDisplaySlot(DisplaySlot.SIDEBAR);
        }
        for (String e : sideEntries) sb.resetScores(e);
        sideEntries.clear();
        String icon = getConfig().getString("display.team-icon", "\u25A0");
        for (Team t : sortedTeams()) {
            String entry = LegacyComponentSerializer.legacySection().serialize(color(t.color + icon + " " + t.name));
            o.getScore(entry).setScore((int) Math.round(teamTotal(t)));
            sideEntries.add(entry);
        }
    }

    private void updateDisplays() {
        refreshTeams();
        updateSidebar();
        if (!getConfig().getBoolean("display.actionbar", true)) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            StringBuilder line = new StringBuilder("&aBalance: &f" + fmt(getBalance(p.getUniqueId())));
            Team t = teams.get(playerTeam.get(p.getUniqueId()));
            if (t != null) line.append(" &7| ").append(t.display()).append(" &a").append(fmt(teamTotal(t)));
            if (eventActive) line.append(" &7| &e").append(formatTime(remainingMinutes));
            p.sendActionBar(color(line.toString()));
        }
    }
}
