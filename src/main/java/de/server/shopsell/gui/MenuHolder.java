package de.server.shopsell.gui;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.HashMap;
import java.util.Map;

public final class MenuHolder implements InventoryHolder {
    public enum MenuType { MAIN, CATEGORY, SELL, CONFIRM }

    private final MenuType type;
    private final String category;
    private final Map<Integer, String> actions = new HashMap<>();
    private Inventory inventory;
    private int amount;

    public MenuHolder(MenuType type, String category) {
        this.type = type;
        this.category = category;
    }

    public MenuType getType() { return type; }
    public String getCategory() { return category; }
    public Map<Integer, String> getActions() { return actions; }
    public void setInventory(Inventory inventory) { this.inventory = inventory; }
    public void setAmount(int amount) { this.amount = amount; }
    public int getAmount() { return amount; }

    @Override
    public Inventory getInventory() { return inventory; }
}
