#pragma once

#include <cstddef>
#include <functional>
#include <stdexcept>
#include <string_view>

enum class SpaceScope {
    Canvas
};

struct SpaceKey {
    SpaceScope scope{SpaceScope::Canvas};
    int id{0};
    bool operator==(const SpaceKey& other) const noexcept {
        return scope == other.scope && id == other.id;
    }
};

namespace std {
template <>
struct hash<SpaceKey> {
    std::size_t operator()(const SpaceKey& key) const noexcept {
        return static_cast<std::size_t>(static_cast<unsigned int>(key.id));
    }
};
}

inline constexpr std::string_view spaceScopeWire(SpaceScope) noexcept {
    return "canvas";
}

inline constexpr std::string_view spaceScopeIdField(SpaceScope) noexcept {
    return "canvas-id";
}

inline constexpr std::string_view spaceScopeNameField(SpaceScope) noexcept {
    return "canvas-name";
}

inline constexpr std::string_view spaceScopeJwtSubject(SpaceScope) noexcept {
    return "canvas-access";
}

inline constexpr std::string_view spaceScopeJwtIdClaim(SpaceScope) noexcept {
    return "canvasId";
}

inline SpaceScope parseSpaceScope(std::string_view raw) {
    if (raw.empty() || raw == "canvas") return SpaceScope::Canvas;
    throw std::invalid_argument("Unknown space scope");
}
