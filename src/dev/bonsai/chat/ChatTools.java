package dev.bonsai.chat;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.ZonedDateTime;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

final class ChatTools {
    enum Tool {
        CALCULATE("calculate", "Калькулятор", "Арифметика: +, -, *, /, проценты и степени."),
        TIME("local_time", "Дата и время", "Текущее время и часовой пояс телефона."),
        CONVERT("convert_units", "Единицы измерения", "Длина, масса, температура и объём."),
        TEXT("text_stats", "Статистика текста", "Количество символов, слов и строк."),
        HISTORY("find_chats", "Поиск по истории", "До пяти цитат из локальной истории с названием чата и номером сообщения."),
        BATTERY("battery_status", "Заряд батареи", "Процент заряда и состояние зарядки.");

        final String id, title, description;
        Tool(String id, String title, String description) {
            this.id = id;
            this.title = title;
            this.description = description;
        }
    }

    static Set<Tool> enabled(SharedPreferences preferences) {
        EnumSet<Tool> enabled = EnumSet.noneOf(Tool.class);
        for (Tool tool : Tool.values()) if (preferences.getBoolean(tool.id, false)) enabled.add(tool);
        return enabled;
    }

    static JSONArray definitions(Set<Tool> enabled) throws JSONException {
        JSONArray tools = new JSONArray();
        for (Tool tool : enabled) {
            JSONObject properties = new JSONObject();
            String description;
            switch (tool) {
                case CALCULATE:
                    description = "Calculate a numeric result. For percent, return a percent of b.";
                    properties.put("operation", choices("add", "subtract", "multiply", "divide", "percent", "power"));
                    properties.put("a", type("number")).put("b", type("number"));
                    break;
                case CONVERT:
                    description = "Convert between units of the same kind.";
                    properties.put("value", type("number"));
                    String[] units = {"mm","cm","m","km","in","ft","mi","g","kg","lb","ml","l","gal_us","c","f","k"};
                    properties.put("from", choices(units)).put("to", choices(units));
                    break;
                case TEXT:
                    description = "Count Unicode characters, words and lines in the supplied text.";
                    properties.put("text", type("string"));
                    break;
                case HISTORY:
                    description = "Search saved local chat messages and return up to five matching excerpts with chat title and message number.";
                    properties.put("query", type("string"));
                    break;
                case TIME:
                    description = "Read the current local date, time and time zone from the device.";
                    break;
                default:
                    description = "Read the device battery percentage and whether it is charging.";
            }
            JSONArray required = properties.names();
            JSONObject schema = type("object").put("properties", properties)
                    .put("required", required == null ? new JSONArray() : required)
                    .put("additionalProperties", false);
            tools.put(new JSONObject().put("type", "function").put("function",
                    new JSONObject().put("name", tool.id).put("description", description).put("parameters", schema)));
        }
        return tools;
    }

    private static JSONObject type(String type) throws JSONException {
        return new JSONObject().put("type", type);
    }

    private static JSONObject choices(String... choices) throws JSONException {
        JSONArray values = new JSONArray();
        for (String value : choices) values.put(value);
        return type("string").put("enum", values);
    }

    static String title(String id) {
        for (Tool tool : Tool.values()) if (tool.id.equals(id)) return tool.title;
        return id;
    }

    static JSONObject execute(String id, String payload, Set<Tool> enabled, Context context, ChatHistory history)
            throws JSONException {
        try {
            for (Tool tool : enabled) {
                if (tool.id.equals(id)) {
                    if (payload.length() > 65_536) throw new IllegalArgumentException("Arguments too long");
                    return invoke(tool, new JSONObject(payload), context, history);
                }
            }
            return new JSONObject().put("error", "This tool is unavailable or disabled.");
        } catch (IllegalArgumentException | ArithmeticException | JSONException failure) {
            return new JSONObject().put("error", failure.getMessage() == null ? "Invalid arguments" : failure.getMessage());
        }
    }

    private static JSONObject invoke(Tool tool, JSONObject args, Context context, ChatHistory history) throws JSONException {
        switch (tool) {
            case CALCULATE: return new JSONObject().put("result", calculate(args).stripTrailingZeros().toString());
            case TIME:
                ZonedDateTime now = ZonedDateTime.now();
                return new JSONObject().put("local_time", now.toOffsetDateTime().toString())
                        .put("timezone", now.getZone().getId());
            case CONVERT:
                String from = args.getString("from"), to = args.getString("to");
                return new JSONObject().put("result", convert(args.getDouble("value"), from, to)).put("unit", to);
            case TEXT:
                String text = args.getString("text");
                return new JSONObject().put("characters", text.codePointCount(0, text.length()))
                        .put("words", text.trim().isEmpty() ? 0 : text.trim().split("(?U)\\s+").length)
                        .put("lines", text.isEmpty() ? 0 : text.split("\\R", -1).length);
            case HISTORY:
                String query = args.getString("query").trim();
                if (query.isEmpty() || query.length() > 300) throw new IllegalArgumentException("Expected a query of 1–300 characters");
                JSONArray matches = new JSONArray();
                for (ChatHistory.Chat chat : history.list(query)) {
                    if (matches.length() == 5) break;
                    if (chat.position < 0 || chat.snippet.isEmpty()) continue;
                    matches.put(new JSONObject().put("title", chat.title).put("chat_id", chat.id)
                            .put("message_number", chat.position + 1).put("quote", chat.snippet));
                }
                return new JSONObject().put("matches", matches);
            case BATTERY:
                BatteryManager battery = context.getSystemService(BatteryManager.class);
                int charge = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                return new JSONObject().put("charge_percent", charge < 0 ? JSONObject.NULL : charge)
                        .put("charging", battery.isCharging());
        }
        throw new IllegalStateException(tool.id);
    }

    private static BigDecimal calculate(JSONObject args) throws JSONException {
        BigDecimal a = number(args, "a"), b = number(args, "b");
        MathContext precision = MathContext.DECIMAL128;
        switch (args.getString("operation")) {
            case "add": return a.add(b, precision);
            case "subtract": return a.subtract(b, precision);
            case "multiply": return a.multiply(b, precision);
            case "divide": return a.divide(b, precision);
            case "percent": return a.multiply(b, precision).movePointLeft(2);
            case "power":
                int exponent = b.intValueExact();
                if (Math.abs((long) exponent) > 1000) throw new IllegalArgumentException("Power must be from -1000 to 1000");
                return a.pow(exponent, precision);
            default: throw new IllegalArgumentException("Unknown arithmetic operation");
        }
    }

    private static BigDecimal number(JSONObject args, String key) throws JSONException {
        String value = args.getString(key);
        if (value.length() > 128) throw new IllegalArgumentException("Number too long");
        BigDecimal number = new BigDecimal(value);
        if (Math.abs((long) number.scale()) > 1000) throw new IllegalArgumentException("Number exponent too large");
        return number;
    }

    private enum Unit {
        MM("length", .001), CM("length", .01), M("length", 1), KM("length", 1000),
        IN("length", .0254), FT("length", .3048), MI("length", 1609.344),
        G("mass", .001), KG("mass", 1), LB("mass", .45359237),
        ML("volume", .001), L("volume", 1), GAL_US("volume", 3.785411784),
        C("temperature", 1), F("temperature", 1), K("temperature", 1);
        final String group;
        final double scale;
        Unit(String group, double scale) { this.group = group; this.scale = scale; }
    }

    private static double convert(double value, String from, String to) {
        Unit a = Unit.valueOf(from.toUpperCase(Locale.ROOT)), b = Unit.valueOf(to.toUpperCase(Locale.ROOT));
        if (!Double.isFinite(value) || !a.group.equals(b.group)) throw new IllegalArgumentException("Incompatible units or invalid value");
        if (a == b) return value;
        if ("temperature".equals(a.group)) {
            double c = a == Unit.F ? (value - 32) / 1.8 : a == Unit.K ? value - 273.15 : value;
            return b == Unit.F ? c * 1.8 + 32 : b == Unit.K ? c + 273.15 : c;
        }
        return value * (a.scale / b.scale);
    }
}
