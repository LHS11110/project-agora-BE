#pragma once
#include <algorithm>
#include <nlohmann/json.hpp>
#include <string>

namespace agora::runtime {
/// Variables sent with one execution: {NAME: "value"}. The VM manager checks them
/// again, with the names its workers keep for themselves.
inline bool validEnvironment(const nlohmann::json& env) {
    if (!env.is_object() || env.size() > 64) return false;
    std::size_t bytes = 0;
    for (const auto& entry : env.items()) {
        const auto& name = entry.key();
        const auto letter = [](char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_'; };
        if (name.empty() || name.size() > 128 || !letter(name.front())
            || !std::all_of(name.begin(), name.end(), [&](char c) { return letter(c) || (c >= '0' && c <= '9'); })
            || !entry.value().is_string()) return false;
        const auto& value = entry.value().get_ref<const std::string&>();
        if (value.find('\0') != std::string::npos) return false;
        bytes += name.size() + value.size();
    }
    return bytes <= 16384;
}
}
