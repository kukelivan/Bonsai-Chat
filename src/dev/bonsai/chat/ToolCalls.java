package dev.bonsai.chat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Map;
import java.util.TreeMap;

final class ToolCalls {
    private static final int MAX_CALLS = 8;
    private static final int MAX_ARGUMENTS = 65_536;
    private final Map<Integer, Call> calls = new TreeMap<>();

    private static final class Call {
        String id = "";
        final StringBuilder name = new StringBuilder();
        final StringBuilder arguments = new StringBuilder();
    }

    void merge(JSONArray fragments) throws JSONException {
        if (fragments == null) return;
        for (int i = 0; i < fragments.length(); i++) {
            JSONObject fragment = fragments.getJSONObject(i);
            int index = fragment.getInt("index");
            if (index < 0 || index >= MAX_CALLS) throw new JSONException("Слишком много вызовов инструментов.");
            Call call = calls.computeIfAbsent(index, ignored -> new Call());
            if (!fragment.isNull("id")) call.id = fragment.getString("id");
            JSONObject function = fragment.optJSONObject("function");
            if (function == null) continue;
            call.name.append(function.optString("name", ""));
            call.arguments.append(function.optString("arguments", ""));
            if (call.name.length() > 128 || call.id.length() > 256 || call.arguments.length() > MAX_ARGUMENTS) {
                throw new JSONException("Слишком длинный вызов инструмента.");
            }
        }
    }

    JSONArray completed() throws JSONException {
        JSONArray result = new JSONArray();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Call call : calls.values()) {
            if (call.id.isEmpty() || call.name.length() == 0 || !ids.add(call.id)) {
                throw new JSONException("Движок вернул неполный вызов инструмента.");
            }
            result.put(new JSONObject().put("id", call.id).put("type", "function").put("function",
                    new JSONObject().put("name", call.name.toString()).put("arguments", call.arguments.toString())));
        }
        return result;
    }
}
