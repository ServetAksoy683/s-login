package com.slogin.store;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** products.yml icindeki bir urun. */
public class Product {

    public static class ItemSpec {
        public String material;
        public int amount = 1;
        public String name;
        public List<String> lore = new ArrayList<>();
        public Map<String, Integer> enchants = new LinkedHashMap<>();
        public boolean unbreakable;
    }

    public String id;
    public boolean enabled = true;
    public String category;
    public String name;
    public double price;
    public String icon = "box";
    public String color = "#b5642a";
    public String shortDesc = "";
    public String description = "";
    public List<String> details = new ArrayList<>();
    public boolean featured;
    public String image = "";
    public String currency = "tl"; // tl = gercek para (TL) | coin = oyun ici bakiye (sikke)
    public String rankGroup = "";
    public double altPrice; // diger para biriminde fiyat (0 = yok)
    public List<ItemSpec> items = new ArrayList<>();
    public List<String> commands = new ArrayList<>();

    /** "tl" ya da "coin" fiyati; o para birimiyle satilmiyorsa 0. */
    public double priceFor(String cur) {
        return currency.equals(cur) ? price : altPrice;
    }
}
