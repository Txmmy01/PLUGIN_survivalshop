package de.server.shopsell;

import de.server.shopsell.gui.MenuHolder;
import de.server.shopsell.gui.MenuHolder.MenuType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.ItemDespawnEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;

public final class ShopSellPlugin extends JavaPlugin implements Listener {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();
    private final Map<String, YamlConfiguration> files = new HashMap<>();
    private NamespacedKey shopTokenKey;
    private Economy economy;

    @Override
    public void onEnable() {
        shopTokenKey = new NamespacedKey(this, "shop_token");
        if (!reloadFiles()) {
            getLogger().severe("Konfiguration konnte nicht geladen werden. Plugin wird deaktiviert.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        setupEconomy();
        Bukkit.getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("shop")).setExecutor(this::shopCommand);
        Objects.requireNonNull(getCommand("sell")).setExecutor(this::sellCommand);
        Objects.requireNonNull(getCommand("chest-give")).setExecutor(this::chestCommand);
        Objects.requireNonNull(getCommand("shopsell")).setExecutor(this::adminCommand);
        getLogger().info("ShopSell 1.0.0 aktiviert (Paper API 26.4.1 / Java 25).");
    }

    private boolean reloadFiles() {
        try {
            Map<String, YamlConfiguration> candidate = new HashMap<>();
            for (String name : List.of("config.yml", "messages.yml", "shop-prices.yml", "sell-prices.yml")) {
                if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
                    throw new IllegalStateException("Plugin-Verzeichnis konnte nicht erstellt werden.");
                }
                if (!new java.io.File(getDataFolder(), name).exists()) saveResource(name, false);
                YamlConfiguration yaml = new YamlConfiguration();
                yaml.load(new java.io.File(getDataFolder(), name));
                candidate.put(name, yaml);
            }
            validate(candidate.get("config.yml"), candidate.get("shop-prices.yml"), candidate.get("sell-prices.yml"));
            files.clear();
            files.putAll(candidate);
            return true;
        } catch (Exception exception) {
            getLogger().log(Level.SEVERE, "Ungültige ShopSell-Konfiguration: " + exception.getMessage(), exception);
            return false;
        }
    }

    private void validate(YamlConfiguration config, YamlConfiguration shop, YamlConfiguration sell) {
        int mainRows = config.getInt("gui.main.rows", 3);
        int categoryRows = config.getInt("gui.category.rows", 6);
        int sellRows = config.getInt("gui.sell.rows", 6);
        if (!validRows(mainRows) || !validRows(categoryRows) || !validRows(sellRows)) {
            throw new IllegalArgumentException("GUI-Reihen müssen zwischen 1 und 6 liegen.");
        }
        ConfigurationSection categories = shop.getConfigurationSection("categories");
        if (categories == null || categories.getKeys(false).isEmpty()) {
            throw new IllegalArgumentException("shop-prices.yml benötigt mindestens eine Kategorie.");
        }
        java.util.Set<Integer> categorySlots = new java.util.HashSet<>();
        for (String category : categories.getKeys(false)) {
            ConfigurationSection section = categories.getConfigurationSection(category);
            if (section == null || !section.getBoolean("enabled", true)) continue;
            requireMaterial(section.getString("material"), "Kategorie " + category);
            int slot = section.getInt("slot", -1);
            if (slot < 0 || slot >= mainRows * 9 || !categorySlots.add(slot)) {
                throw new IllegalArgumentException("Ungültiger oder doppelter Kategorie-Slot: " + category);
            }
            ConfigurationSection categoryGui = section.getConfigurationSection("gui");
            int rows = categoryGui == null ? categoryRows : categoryGui.getInt("rows", categoryRows);
            if (!validRows(rows)) throw new IllegalArgumentException("Ungültige GUI-Reihen für Kategorie: " + category);
            ConfigurationSection items = section.getConfigurationSection("items");
            if (items == null) continue;
            java.util.Set<Integer> itemSlots = new java.util.HashSet<>();
            for (String id : items.getKeys(false)) {
                ConfigurationSection item = items.getConfigurationSection(id);
                if (item == null || !item.getBoolean("enabled", true)) continue;
                requireMaterial(item.getString("material"), "Shop-Item " + category + "." + id);
                validPrice(item.getDouble("price", -1), "Shop-Item " + category + "." + id);
                int itemSlot = item.getInt("slot", -1);
                if (itemSlot < 0 || itemSlot >= rows * 9 || !itemSlots.add(itemSlot)) {
                    throw new IllegalArgumentException("Ungültiger oder doppelter Item-Slot: " + category + "." + id);
                }
                int configuredAmount = item.getInt("amount", 1);
                Material configuredMaterial = Material.matchMaterial(item.getString("material", ""));
                if (configuredAmount < 1 || configuredAmount > configuredMaterial.getMaxStackSize()) {
                    throw new IllegalArgumentException("Item-Menge muss zwischen 1 und " + configuredMaterial.getMaxStackSize() + " liegen: " + id);
                }
            }
        }
        ConfigurationSection sellItems = sell.getConfigurationSection("items");
        if (sellItems == null || sellItems.getKeys(false).isEmpty()) {
            throw new IllegalArgumentException("sell-prices.yml benötigt mindestens ein Item.");
        }
        int enabledSellItems = 0;
        java.util.Set<Integer> sellSlots = new java.util.HashSet<>();
        for (String id : sellItems.getKeys(false)) {
            ConfigurationSection item = sellItems.getConfigurationSection(id);
            if (item == null || !item.getBoolean("enabled", true)) continue;
            requireMaterial(item.getString("material"), "Sell-Item " + id);
            validPrice(item.getDouble("price", -1), "Sell-Item " + id);
            int nextFreeSellSlot = 0;
            while (nextFreeSellSlot < sellRows * 9 && sellSlots.contains(nextFreeSellSlot)) nextFreeSellSlot++;
            int itemSlot = item.getInt("slot", nextFreeSellSlot);
            if (itemSlot < 0 || itemSlot >= sellRows * 9 || !sellSlots.add(itemSlot)) {
                throw new IllegalArgumentException("Ungültiger oder doppelter Sell-Item-Slot: " + id);
            }
            enabledSellItems++;
        }
        if (enabledSellItems == 0 || enabledSellItems > sellRows * 9) {
            throw new IllegalArgumentException("Die Anzahl aktiver Sell-Items muss zwischen 1 und der GUI-Kapazität liegen.");
        }
        int confirmRows = config.getInt("gui.confirmation.rows", 3);
        if (!validRows(confirmRows)) throw new IllegalArgumentException("Bestätigungs-GUI benötigt 1 bis 6 Reihen.");
        int confirmSlot = config.getInt("gui.confirmation.confirm-slot", 11);
        int cancelSlot = config.getInt("gui.confirmation.cancel-slot", 15);
        if (confirmSlot < 0 || cancelSlot < 0 || confirmSlot >= confirmRows * 9 || cancelSlot >= confirmRows * 9 || confirmSlot == cancelSlot || confirmSlot == confirmRows * 9 / 2 || cancelSlot == confirmRows * 9 / 2) {
            throw new IllegalArgumentException("Bestätigungs-Slots sind ungültig oder überschneiden sich mit dem Vorschau-Slot.");
        }
        requireMaterial(config.getString("gui.confirmation.confirm-material", "LIME_CONCRETE"), "Bestätigungs-Button");
        requireMaterial(config.getString("gui.confirmation.cancel-material", "RED_CONCRETE"), "Abbrechen-Button");
        int maxBuy = config.getInt("settings.max-buy-amount", 64);
        int maxSell = config.getInt("settings.max-sell-amount", 2304);
        if (maxBuy < 1 || maxBuy > 2304 || maxSell < 1 || maxSell > 2304) {
            throw new IllegalArgumentException("Maximale Kauf-/Verkaufsmenge muss zwischen 1 und 2304 liegen.");
        }
        requireMaterial(config.getString("chest.material", "CHEST"), "Shop-Kiste");
        requireMaterial(config.getString("settings.filler-material", "GRAY_STAINED_GLASS_PANE"), "GUI-Füllmaterial");
    }

    private boolean validRows(int rows) { return rows >= 1 && rows <= 6; }

    private void requireMaterial(String value, String label) {
        if (value == null || Material.matchMaterial(value) == null || Material.matchMaterial(value) == Material.AIR) {
            throw new IllegalArgumentException("Ungültiges Material bei " + label + ": " + value);
        }
    }

    private void validPrice(double price, String label) {
        if (!Double.isFinite(price) || price < 0) throw new IllegalArgumentException("Preis muss endlich und >= 0 sein: " + label);
    }

    private YamlConfiguration cfg() { return files.get("config.yml"); }
    private YamlConfiguration msg() { return files.get("messages.yml"); }
    private YamlConfiguration shop() { return files.get("shop-prices.yml"); }
    private YamlConfiguration sell() { return files.get("sell-prices.yml"); }

    private boolean setupEconomy() {
        if (!cfg().getBoolean("settings.economy.enabled", true)) {
            economy = null;
            getLogger().info("Vault-Economy wurde in der Konfiguration deaktiviert.");
            return false;
        }
        if (!cfg().getString("settings.economy.provider", "VAULT").equalsIgnoreCase("VAULT")) {
            economy = null;
            getLogger().severe("Nicht unterstützter Economy-Provider. Unterstützt wird VAULT.");
            return false;
        }
        if (Bukkit.getPluginManager().getPlugin("Vault") == null) {
            economy = null;
            getLogger().warning("Vault nicht gefunden. Kauf- und Verkaufstransaktionen sind deaktiviert.");
            return false;
        }
        RegisteredServiceProvider<Economy> registration = Bukkit.getServicesManager().getRegistration(Economy.class);
        economy = registration == null ? null : registration.getProvider();
        if (economy == null) getLogger().warning("Kein Vault-Economy-Provider registriert.");
        return economy != null;
    }

    private boolean shopCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { send(sender, "player-only"); return true; }
        if (!sender.hasPermission("shopsell.shop")) { send(sender, "no-permission"); return true; }
        openShop(player);
        return true;
    }

    private boolean sellCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { send(sender, "player-only"); return true; }
        if (!sender.hasPermission("shopsell.sell")) { send(sender, "no-permission"); return true; }
        openSell(player);
        return true;
    }

    private boolean chestCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { send(sender, "player-only"); return true; }
        if (!sender.hasPermission("shopsell.chestgive")) { send(sender, "no-permission"); return true; }
        if (!cfg().getBoolean("chest.enabled", true)) { send(sender, "invalid-item"); return true; }
        ItemStack token = new ItemStack(Material.matchMaterial(cfg().getString("chest.material", "CHEST")));
        ItemMeta meta = token.getItemMeta();
        meta.displayName(color(cfg().getString("chest.name", "&6&lShop")));
        meta.lore(cfg().getStringList("chest.lore").stream().map(this::color).toList());
        int model = cfg().getInt("chest.custom-model-data", 0);
        if (model > 0) meta.setCustomModelData(model);
        meta.getPersistentDataContainer().set(shopTokenKey, PersistentDataType.BYTE, (byte) 1);
        token.setItemMeta(meta);
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(token);
        if (!leftovers.isEmpty()) {
            send(player, "inventory-full");
            return true;
        }
        send(player, "chest-given");
        return true;
    }

    private boolean adminCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1 || !args[0].equalsIgnoreCase("reload")) {
            sender.sendMessage(color("&cVerwendung: /shopsell reload"));
            return true;
        }
        if (!sender.hasPermission("shopsell.reload")) { send(sender, "no-permission"); return true; }
        if (reloadFiles()) {
            setupEconomy();
            send(sender, "reload-success");
        } else send(sender, "reload-failed");
        return true;
    }

    private void openShop(Player player) {
        int rows = cfg().getInt("gui.main.rows", 3);
        MenuHolder holder = new MenuHolder(MenuType.MAIN, null);
        Inventory inventory = Bukkit.createInventory(holder, rows * 9, color(cfg().getString("gui.main.title", "&8Shop")));
        holder.setInventory(inventory);
        fill(inventory);
        ConfigurationSection categories = shop().getConfigurationSection("categories");
        if (categories != null) for (String id : categories.getKeys(false)) {
            ConfigurationSection category = categories.getConfigurationSection(id);
            if (category == null || !category.getBoolean("enabled", true)) continue;
            ItemStack icon = makeItem(category.getString("material"), category.getString("name", id),
                    category.getStringList("lore"), 1, category.getInt("custom-model-data", 0));
            inventory.setItem(category.getInt("slot"), icon);
            holder.getActions().put(category.getInt("slot"), id);
        }
        player.openInventory(inventory);
    }

    private void openCategory(Player player, String id) {
        ConfigurationSection category = shop().getConfigurationSection("categories." + id);
        if (category == null || !category.getBoolean("enabled", true)) return;
        ConfigurationSection categoryGui = category.getConfigurationSection("gui");
        int rows = categoryGui == null ? cfg().getInt("gui.category.rows", 6)
                : categoryGui.getInt("rows", cfg().getInt("gui.category.rows", 6));
        MenuHolder holder = new MenuHolder(MenuType.CATEGORY, id);
        String titleTemplate = categoryGui == null ? cfg().getString("gui.category.title", "&8%category%")
                : categoryGui.getString("title", cfg().getString("gui.category.title", "&8%category%"));
        String title = titleTemplate.replace("%category%", strip(category.getString("name", id)));
        Inventory inventory = Bukkit.createInventory(holder, rows * 9, color(title));
        holder.setInventory(inventory);
        fill(inventory);
        ConfigurationSection items = category.getConfigurationSection("items");
        if (items != null) for (String itemId : items.getKeys(false)) {
            ConfigurationSection item = items.getConfigurationSection(itemId);
            if (item == null || !item.getBoolean("enabled", true)) continue;
            List<String> lore = new ArrayList<>(item.getStringList("lore"));
            lore.add("&7Preis: &a" + money(item.getDouble("price")) + currency());
            lore.add("&eKlicke zum Kaufen");
            int slot = item.getInt("slot");
            inventory.setItem(slot, makeItem(item.getString("material"), item.getString("name", itemId), lore, item.getInt("amount", 1), item.getInt("custom-model-data", 0)));
            holder.getActions().put(slot, itemId);
        }
        player.openInventory(inventory);
    }

    private void openSell(Player player) {
        int rows = cfg().getInt("gui.sell.rows", 6);
        MenuHolder holder = new MenuHolder(MenuType.SELL, null);
        Inventory inventory = Bukkit.createInventory(holder, rows * 9, color(cfg().getString("gui.sell.title", "&8Verkaufen")));
        holder.setInventory(inventory);
        fill(inventory);
        ConfigurationSection items = sell().getConfigurationSection("items");
        int nextSlot = 0;
        if (items != null) for (String id : items.getKeys(false)) {
            ConfigurationSection item = items.getConfigurationSection(id);
            if (item == null || !item.getBoolean("enabled", true)) continue;
            while (nextSlot < inventory.getSize() && holder.getActions().containsKey(nextSlot)) nextSlot++;
            int slot = item.contains("slot") ? item.getInt("slot") : nextSlot;
            if (slot < 0 || slot >= inventory.getSize() || holder.getActions().containsKey(slot)) {
                getLogger().warning("Sell-Item übersprungen wegen ungültigem Slot: " + id);
                continue;
            }
            Material material = Material.matchMaterial(item.getString("material", ""));
            int count = count(player, material);
            List<String> lore = new ArrayList<>(item.getStringList("lore"));
            lore.add("&7Im Inventar: &f" + count);
            lore.add("&7Stückpreis: &a" + money(item.getDouble("price")) + currency());
            lore.add("&eKlicke zum Auswählen");
            inventory.setItem(slot, makeItem(material.name(), item.getString("name", id), lore, Math.max(1, Math.min(64, count)), item.getInt("custom-model-data", 0)));
            holder.getActions().put(slot, id);
        }
        player.openInventory(inventory);
    }

    private void openConfirmation(Player player, String id) {
        ConfigurationSection item = sell().getConfigurationSection("items." + id);
        if (item == null || !item.getBoolean("enabled", true)) return;
        Material material = Material.matchMaterial(item.getString("material", ""));
        int amount = count(player, material);
        if (amount <= 0) { send(player, "invalid-item"); return; }
        int max = Math.max(1, cfg().getInt("settings.max-sell-amount", 2304));
        amount = Math.min(amount, max);
        MenuHolder holder = new MenuHolder(MenuType.CONFIRM, id);
        Inventory inventory = Bukkit.createInventory(holder, cfg().getInt("gui.confirmation.rows", 3) * 9, color(cfg().getString("gui.confirmation.title", "&8Verkauf bestätigen")));
        holder.setInventory(inventory);
        fill(inventory);
        double total = item.getDouble("price") * amount;
        int previewSlot = inventory.getSize() / 2;
        inventory.setItem(previewSlot, makeItem(material.name(), item.getString("name", id),
                List.of("&7Menge: &f" + amount, "&7Auszahlung: &a" + money(total) + currency()), Math.max(1, Math.min(64, amount)), item.getInt("custom-model-data", 0)));
        int confirmSlot = cfg().getInt("gui.confirmation.confirm-slot", 11);
        int cancelSlot = cfg().getInt("gui.confirmation.cancel-slot", 15);
        inventory.setItem(confirmSlot, makeItem(cfg().getString("gui.confirmation.confirm-material", "LIME_CONCRETE"),
                "&aVerkauf bestätigen", List.of("&7" + amount + " Items verkaufen"), 1));
        inventory.setItem(cancelSlot, makeItem(cfg().getString("gui.confirmation.cancel-material", "RED_CONCRETE"),
                "&cAbbrechen", List.of("&7Zurück zum Verkaufsmenü"), 1));
        holder.getActions().put(confirmSlot, "confirm");
        holder.getActions().put(cancelSlot, "cancel");
        holder.setAmount(amount);
        player.openInventory(inventory);
    }

    private void fill(Inventory inventory) {
        if (!cfg().getBoolean("settings.fill-empty-slots", true)) return;
        Material filler = Material.matchMaterial(cfg().getString("settings.filler-material", "GRAY_STAINED_GLASS_PANE"));
        if (filler == null) return;
        ItemStack pane = makeItem(filler.name(), cfg().getString("settings.filler-name", " "), List.of(), 1);
        for (int i = 0; i < inventory.getSize(); i++) if (inventory.getItem(i) == null) inventory.setItem(i, pane);
    }

    private ItemStack makeItem(String materialName, String name, List<String> lore, int amount) {
        return makeItem(materialName, name, lore, amount, 0);
    }

    private ItemStack makeItem(String materialName, String name, List<String> lore, int amount, int customModelData) {
        Material material = Material.matchMaterial(materialName == null ? "" : materialName);
        if (material == null || material.isAir()) material = Material.BARRIER;
        ItemStack item = new ItemStack(material, Math.max(1, Math.min(material.getMaxStackSize(), amount)));
        ItemMeta meta = item.getItemMeta();
        meta.displayName(color(name == null ? material.name() : name));
        if (lore != null && !lore.isEmpty()) meta.lore(lore.stream().map(this::color).toList());
        if (customModelData > 0) meta.setCustomModelData(customModelData);
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        boolean tokenInHotbar = event.getHotbarButton() >= 0
                && isShopToken(player.getInventory().getItem(event.getHotbarButton()));
        boolean tokenInOffhandSwap = event.getClick() == org.bukkit.event.inventory.ClickType.SWAP_OFFHAND
                && isShopToken(player.getInventory().getItemInOffHand());
        boolean tokenInView = event.getAction() == org.bukkit.event.inventory.InventoryAction.COLLECT_TO_CURSOR
                && (java.util.Arrays.stream(event.getView().getTopInventory().getContents()).anyMatch(this::isShopToken)
                || java.util.Arrays.stream(player.getInventory().getStorageContents()).anyMatch(this::isShopToken));
        if (isShopToken(event.getCurrentItem()) || isShopToken(event.getCursor()) || tokenInHotbar || tokenInOffhandSwap || tokenInView) {
            event.setCancelled(true);
            return;
        }
        if (!(event.getView().getTopInventory().getHolder(false) instanceof MenuHolder holder)) return;
        event.setCancelled(true);
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) return;
        String action = holder.getActions().get(slot);
        if (action == null) return;
        switch (holder.getType()) {
            case MAIN -> openCategory(player, action);
            case CATEGORY -> buy(player, holder.getCategory(), action, event.isShiftClick());
            case SELL -> openConfirmation(player, action);
            case CONFIRM -> {
                if (action.equals("cancel")) {
                    send(player, "sell-cancelled");
                    openSell(player);
                } else if (action.equals("confirm")) executeSale(player, holder.getCategory(), holder.getAmount());
            }
        }
    }

    private void buy(Player player, String categoryId, String itemId, boolean shift) {
        if (economy == null && !setupEconomy()) { send(player, "economy-unavailable"); return; }
        ConfigurationSection item = shop().getConfigurationSection("categories." + categoryId + ".items." + itemId);
        if (item == null || !item.getBoolean("enabled", true)) { send(player, "invalid-item"); return; }
        Material material = Material.matchMaterial(item.getString("material", ""));
        int baseAmount = item.getInt("amount", 1);
        int amount = baseAmount;
        if (shift && cfg().getBoolean("settings.shift-buy-stack", true)) {
            amount = Math.min(cfg().getInt("settings.max-buy-amount", 64), material.getMaxStackSize());
        }
        amount = Math.max(1, amount);
        double price = item.getDouble("price") * ((double) amount / baseAmount);
        if (!Double.isFinite(price) || price < 0) { send(player, "transaction-failed"); return; }
        ItemStack purchased = makeItem(material.name(), item.getString("name", itemId), item.getStringList("lore"), amount);
        Inventory simulation = Bukkit.createInventory(null, 36);
        ItemStack[] contents = player.getInventory().getStorageContents();
        for (int i = 0; i < contents.length; i++) simulation.setItem(i, contents[i] == null ? null : contents[i].clone());
        if (!simulation.addItem(purchased.clone()).isEmpty()) { send(player, "inventory-full"); return; }
        net.milkbowl.vault.economy.EconomyResponse withdrawal;
        try {
            withdrawal = economy.withdrawPlayer(player, price);
        } catch (RuntimeException exception) {
            getLogger().log(Level.SEVERE, "Vault-Auszahlung beim Kauf fehlgeschlagen.", exception);
            send(player, "transaction-failed");
            return;
        }
        if (withdrawal == null || !withdrawal.transactionSuccess()) { send(player, "not-enough-money"); play(player, "error"); return; }
        if (!player.getInventory().addItem(purchased).isEmpty()) {
            try {
                var refund = economy.depositPlayer(player, price);
                if (refund == null || !refund.transactionSuccess()) getLogger().severe("Rückerstattung nach fehlgeschlagener Item-Ausgabe fehlgeschlagen: " + player.getUniqueId());
            } catch (RuntimeException exception) {
                getLogger().log(Level.SEVERE, "Rückerstattung nach fehlgeschlagenem Kauf fehlgeschlagen: " + player.getUniqueId(), exception);
            }
            send(player, "transaction-failed");
            return;
        }
        send(player, "purchase-success", Map.of("%amount%", String.valueOf(amount), "%item%", strip(item.getString("name", itemId)),
                "%price%", money(price)));
        play(player, "purchase");
        logTransaction(player, "BUY", material.name(), amount, price);
    }

    private void executeSale(Player player, String id, int requestedAmount) {
        if (economy == null && !setupEconomy()) { send(player, "economy-unavailable"); return; }
        ConfigurationSection item = sell().getConfigurationSection("items." + id);
        if (item == null || !item.getBoolean("enabled", true)) { send(player, "invalid-item"); return; }
        Material material = Material.matchMaterial(item.getString("material", ""));
        int amount = Math.min(requestedAmount, count(player, material));
        if (amount <= 0) { send(player, "invalid-item"); openSell(player); return; }
        double total = item.getDouble("price") * amount;
        if (!Double.isFinite(total)) { send(player, "transaction-failed"); return; }
        int remaining = amount;
        ItemStack[] before = player.getInventory().getStorageContents();
        ItemStack[] snapshot = new ItemStack[before.length];
        for (int i = 0; i < before.length; i++) snapshot[i] = before[i] == null ? null : before[i].clone();
        for (int i = 0; i < before.length && remaining > 0; i++) {
            ItemStack stack = before[i];
            if (stack == null || stack.getType() != material || isShopToken(stack)) continue;
            int take = Math.min(remaining, stack.getAmount());
            if (take == stack.getAmount()) player.getInventory().setItem(i, null);
            else {
                ItemStack reduced = stack.clone();
                reduced.setAmount(stack.getAmount() - take);
                player.getInventory().setItem(i, reduced);
            }
            remaining -= take;
        }
        if (remaining > 0) {
            player.getInventory().setStorageContents(snapshot);
            send(player, "transaction-failed");
            return;
        }
        net.milkbowl.vault.economy.EconomyResponse deposit;
        try {
            deposit = economy.depositPlayer(player, total);
        } catch (RuntimeException exception) {
            player.getInventory().setStorageContents(snapshot);
            getLogger().log(Level.SEVERE, "Vault-Auszahlung beim Verkauf fehlgeschlagen; Inventar wurde wiederhergestellt.", exception);
            send(player, "transaction-failed");
            return;
        }
        if (deposit == null || !deposit.transactionSuccess()) {
            player.getInventory().setStorageContents(snapshot);
            send(player, "transaction-failed");
            return;
        }
        send(player, "sell-success", Map.of("%amount%", String.valueOf(amount), "%item%", strip(item.getString("name", id)),
                "%price%", money(total)));
        play(player, "sell");
        logTransaction(player, "SELL", material.name(), amount, total);
        openSell(player);
    }

    private int count(Player player, Material material) {
        if (material == null) return 0;
        int total = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack != null && stack.getType() == material && !isShopToken(stack)) total += stack.getAmount();
        }
        return total;
    }

    private boolean isShopToken(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(shopTokenKey, PersistentDataType.BYTE);
    }

    @EventHandler
    public void onShopTokenUse(PlayerInteractEvent event) {
        if (!cfg().getBoolean("chest.enabled", true) || !isShopToken(event.getItem())) return;
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        event.setCancelled(true);
        openShop(event.getPlayer());
    }

    @EventHandler
    public void onShopTokenPlace(BlockPlaceEvent event) {
        if (isShopToken(event.getItemInHand())) event.setCancelled(true);
    }

    @EventHandler
    public void onShopTokenDrop(PlayerDropItemEvent event) {
        if (isShopToken(event.getItemDrop().getItemStack())) event.setCancelled(true);
    }

    @EventHandler
    public void onShopTokenEntityDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Item item && isShopToken(item.getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onShopTokenDespawn(ItemDespawnEvent event) {
        if (isShopToken(event.getEntity().getItemStack())) event.setCancelled(true);
    }

    @EventHandler
    public void onShopTokenMove(InventoryMoveItemEvent event) {
        if (isShopToken(event.getItem())) event.setCancelled(true);
    }

    @EventHandler
    public void onShopTokenDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof MenuHolder
                || isShopToken(event.getOldCursor())
                || event.getNewItems().values().stream().anyMatch(this::isShopToken)) {
            event.setCancelled(true);
        }
    }

    private Component color(String input) {
        if (input == null) return Component.empty();
        String converted = input.replaceAll("(?i)&#([0-9a-f])([0-9a-f])([0-9a-f])([0-9a-f])([0-9a-f])([0-9a-f])",
                "§x§$1§$2§$3§$4§$5§$6").replace('&', '§');
        return LEGACY.deserialize(converted);
    }

    private String strip(String input) {
        if (input == null) return "";
        return input.replaceAll("(?i)&[0-9A-FK-OR]", "").replaceAll("(?i)&#[0-9A-F]{6}", "");
    }

    private String currency() { return cfg().getString("settings.currency-symbol", "$"); }

    private String money(double value) {
        DecimalFormat format = new DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(Locale.US));
        return format.format(value);
    }

    private void send(CommandSender sender, String key) { send(sender, key, Map.of()); }

    private void send(CommandSender sender, String key, Map<String, String> replacements) {
        String prefix = msg().getString("prefix", cfg().getString("settings.prefix", ""));
        String body = msg().getString(key, "&cFehlende Nachricht: " + key);
        for (Map.Entry<String, String> entry : replacements.entrySet()) body = body.replace(entry.getKey(), entry.getValue());
        body = body.replace("%currency%", currency());
        sender.sendMessage(color(prefix + body));
    }

    private void play(Player player, String key) {
        if (!cfg().getBoolean("settings.sounds.enabled", true)) return;
        String soundName = cfg().getString("settings.sounds." + key, "");
        if (soundName == null || soundName.isBlank()) return;
        Sound sound = Registry.SOUND_EVENT.get(NamespacedKey.minecraft(soundName.toLowerCase(Locale.ROOT)));
        if (sound == null) {
            getLogger().warning("Unbekannter Sound: " + soundName);
            return;
        }
        player.playSound(player.getLocation(), sound, 1f, 1f);
    }

    private void logTransaction(Player player, String type, String material, int amount, double price) {
        if (cfg().getBoolean("settings.logging.enabled", true)
                && cfg().getBoolean("settings.logging.transactions", true)) {
            getLogger().info(type + " uuid=" + player.getUniqueId() + " item=" + material + " amount=" + amount + " value=" + price);
        }
    }
}
