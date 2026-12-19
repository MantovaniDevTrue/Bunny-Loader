#include "content/textures/TexturePacks.h"
#include "content/textures/TexturePackNames.h"
#include "content/common/ContentAssets.h"
#include "il2cpp/Api.h"
#include "il2cpp/Resolver.h"
#include "il2cpp/Signature.h"
#include <cassert>
#include <cstdarg>
#include <cstdlib>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <map>
#include <string>
#include <cstring>
#include <unistd.h>
#include <thread>
#include <sys/prctl.h>
#include "hook/HookManager.h"

struct FieldInfo { std::string name; Il2CppArray* array; };
struct Asset : Il2CppObject { int width = 16, height = 16, state = 2; std::string name; Il2CppObject* value = this; Il2CppObject* source = nullptr; };
namespace {
std::map<std::string, FieldInfo> fields;
std::map<uint32_t, Il2CppObject*> handles;
uint32_t nextHandle = 1;
int loads = 0, destroyed = 0, mismatches = 0;
bool settled = false;
std::vector<Il2CppObject*> namedAssets;
void (*loadHook)(Il2CppObject*, const MethodInfo*) = nullptr;
struct Install { void* replacement; };
std::vector<Install> installs;
struct SimRect { int32_t x, y, w, h; };
Asset vanillaFrame = [] { Asset a; a.width = 272; a.height = 180; return a; }();
auto** data(FieldInfo& f) { return static_cast<Il2CppObject**>(arrayData(f.array)); }
void file(const std::filesystem::path& root, const std::string& pack, const std::string& name, const char* text) {
    auto path = root / pack / "Images" / name;
    std::filesystem::create_directories(path.parent_path());
    std::ofstream(path) << text;
}
}
namespace bl::il2cpp {
Api& api() {
    static Api a = [] {
        Api x;
        x.field_static_get_value = [](FieldInfo* f, void* out) {
            if (f->name == "_isAsyncLoadComplete") *static_cast<bool*>(out) = settled;
            else if (f->name == "showSplash" || f->name == "playerInventory") *static_cast<bool*>(out) = false;
            else *static_cast<Il2CppArray**>(out) = f->array;
        };
        x.field_get_type = [](FieldInfo*) { return reinterpret_cast<const Il2CppType*>(1); };
        x.class_from_il2cpp_type = [](const Il2CppType*) { return reinterpret_cast<Il2CppClass*>(1); };
        x.class_get_element_class = [](Il2CppClass*) { return reinterpret_cast<Il2CppClass*>(1); };
        x.field_get_name = [](FieldInfo* f) { return f->name.c_str(); };
        x.gchandle_new = [](Il2CppObject* o, bool) { uint32_t h = nextHandle++; handles[h] = o; return h; };
        x.gchandle_free = [](uint32_t h) { assert(handles.erase(h) == 1); };
        x.gchandle_get_target = [](uint32_t h) { return handles.at(h); };
        x.class_get_method_from_name = [](Il2CppClass*, const char*, int) { return reinterpret_cast<const MethodInfo*>(1); };
        return x;
    }();
    return a;
}
Il2CppClass* findClass(const TypeRef&) { return reinterpret_cast<Il2CppClass*>(1); }
FieldInfo* findField(Il2CppClass*, std::string_view name) {
    auto it = fields.find(std::string(name));
    if (it != fields.end()) return &it->second;
    if (name == "_isAsyncLoadComplete" || name == "showSplash" || name == "playerInventory")
        return &fields.emplace(std::string(name), FieldInfo{std::string(name), nullptr}).first->second;
    return nullptr;
}
int32_t fieldOffset(Il2CppClass*, std::string_view name) {
    Asset probe;
    const char* base = reinterpret_cast<const char*>(&probe);
    const char* at = name == "Width" ? reinterpret_cast<const char*>(&probe.width)
                   : name == "Height" ? reinterpret_cast<const char*>(&probe.height)
                                      : reinterpret_cast<const char*>(&probe.value);
    return static_cast<int32_t>(at - base);
}
Signature parseSignature(std::string_view) { return {}; }
const MethodInfo* findMethodBySignature(Il2CppClass*, const Signature&, bool*, const MethodInfo**) {
    return reinterpret_cast<const MethodInfo*>(1);
}
}
namespace bl::hook {
bool install(const MethodInfo*, void* replacement, void** original) {
    // Install order in this test: asset load hook, Texture_Layout.get_Texture
    // (any active pack), then the draw/end hooks (float, ref, vector, dest,
    // dest-simple, End). The game's get_Texture returns the vanilla frame.
    if (installs.empty()) {
        loadHook = reinterpret_cast<void (*)(Il2CppObject*, const MethodInfo*)>(replacement);
        *original = reinterpret_cast<void*>(+[](Il2CppObject*, const MethodInfo*) {});
    } else if (installs.size() == 1) {
        *original = reinterpret_cast<void*>(+[](void*, const MethodInfo*) -> void* { return &vanillaFrame; });
    } else {
        *original = reinterpret_cast<void*>(+[](void*, void*, SimRect, uint32_t, const MethodInfo*) {});
    }
    installs.push_back({replacement});
    return true;
}
}
namespace bl::runtime {
bool contentSettled() { return settled; }
namespace content {
Il2CppObject* loadPackTexture(const std::string& path, int* w, int* h) {
    ++loads;
    std::ifstream in(path);
    if (!(in >> *w >> *h)) return nullptr;
    auto* a = new Asset;
    a->width = *w; a->height = *h;
    return a;
}
bool textureAssetSize(Il2CppObject* o, int* w, int* h) {
    auto* a = static_cast<Asset*>(static_cast<Asset*>(o)->value);
    if (!a) return false;
    *w = a->width; *h = a->height; return true;
}
Il2CppClass* textureAssetClass() { return reinterpret_cast<Il2CppClass*>(2); }
std::string textureAssetName(Il2CppObject* o) { return static_cast<Asset*>(o)->name; }
Il2CppObject* textureAssetValue(Il2CppObject* o) { return o ? static_cast<Asset*>(o)->value : nullptr; }
Il2CppObject* textureAssetSource(Il2CppObject* o) { return static_cast<Asset*>(o)->source; }
int textureAssetState(Il2CppObject* o) { return static_cast<Asset*>(o)->state; }
bool replaceTextureAssetValue(Il2CppObject* o, Il2CppObject* value, Il2CppObject* source, int state) {
    assert(value || state != 2); auto* a = static_cast<Asset*>(o); a->value = value; a->source = source; a->state = state; return true;
}
std::vector<Il2CppObject*> textureAssets() { return namedAssets; }
void destroyGameTexture(Il2CppObject* o) { ++destroyed; delete static_cast<Asset*>(o); }
bool setTableElement(FieldInfo* f, int i, Il2CppObject* o) { data(*f)[i] = o; return true; }
}
}
namespace bl::log {
void write(int, const char* fmt, ...) {
    if (std::string(fmt).find("size mismatch") != std::string::npos) ++mismatches;
}
}
int main() {
    prctl(PR_SET_NAME, "UnityMain", 0, 0, 0);
    using bl::runtime::textures::targetFor;
    const std::map<std::string, std::string> names = {
        {"Item_1.png", "Item"}, {"NPC_1.png", "Npc"}, {"Projectile_1.png", "Projectile"},
        {"Tiles_1.png", "Tile"}, {"Wall_1.png", "Wall"}, {"Buff_1.png", "Buff"}, {"Gore_1.png", "Gore"},
        {"Armor_Head_1.png", "ArmorHead"}, {"Armor_Body_1.png", "ArmorBody"},
        {"Armor_Arm_1.png", "ArmorArm"}, {"Armor_Legs_1.png", "ArmorLeg"},
        {"Female_Body_1.png", "FemaleBody"}, {"Armor/Armor_1.png", "ArmorBodyComposite"}
    };
    for (const auto& [name, table] : names) {
        auto t = targetFor(name); assert(t.table == table && t.index == 1);
        auto* array = static_cast<Il2CppArray*>(std::calloc(1, sizeof(Il2CppArray) + 4 * sizeof(void*)));
        array->length = 4;
        auto& f = fields.emplace(table, FieldInfo{table, array}).first->second;
        for (int i = 0; i < 4; ++i) data(f)[i] = new Asset;
    }
    for (const auto& name : {"NPC_-1.png", "Item_.png", "Item_2147483648.png", "Item_1 (Alternative).png", "Misc/NPC_1.png", "UI/Bestiary/NPC_1.png", "Extra_1.png", "Item_1.jpg", "NPC_1.PNG", "Item_1.png/evil"}) {
        assert(targetFor(name).index == -1);
    }
    assert(targetFor("Item_2147483647.png").index == 2147483647);
    auto root = std::filesystem::temp_directory_path() / ("bunny-textures-" + std::to_string(getpid()));
    std::filesystem::create_directories(root);
    std::map<std::string, Il2CppObject*> originals;
    for (const auto& [name, table] : names) {
        originals[table] = data(fields.at(table))[1];
        static_cast<Asset*>(originals[table])->name = "Images/" + name.substr(0, name.size() - 4);
        file(root, "upper", name, "32 16");
        file(root, "lower", name, "48 16");
    }
    file(root, "upper", "Item_2.png", "corrupt");
    file(root, "lower", "Item_2.png", "16 16");
    file(root, "upper", "Item_99.png", "16 16");
    file(root, "upper", "Misc/NPC_3.png", "100 100");
    file(root, "upper", "Item_1 (Alternative).png", "100 100");
    file(root, "script", "NPC_3.png", "100 100");
    std::filesystem::create_symlink(root / "upper/Images/Item_1.png", root / "upper/Images/Item_3.png");
    auto* unchanged = data(fields.at("Npc"))[3];
    static_cast<Asset*>(unchanged)->name = "Images/NPC_3";
    auto* restoredItem2 = data(fields.at("Item"))[2];
    static_cast<Asset*>(restoredItem2)->name = "Images/Item_2";
    bl::runtime::configureTexturePacks(root.string(), {{"upper", "@texture"}, {"script", "main.js"}, {"lower", "@texture"}});
    bl::runtime::tickTexturePacks(); assert(loads == 0);
    settled = true; bl::runtime::tickTexturePacks();
    // Replacement swaps the asset Value when the game loads the asset.
    for (const auto& [table, original] : originals) loadHook(original, nullptr);
    loadHook(restoredItem2, nullptr);
    for (const auto& [table, original] : originals)
        assert(static_cast<Asset*>(static_cast<Asset*>(original)->value)->width == 32);
    assert(loads == static_cast<int>(names.size()) + 2);
    assert(mismatches == static_cast<int>(names.size()));
    assert(static_cast<Asset*>(unchanged)->value == unchanged);
    assert(static_cast<Asset*>(static_cast<Asset*>(restoredItem2)->value)->width == 16);
    bl::runtime::tickTexturePacks(); assert(loads == static_cast<int>(names.size()) + 2);
    bl::runtime::configureTexturePacks(root.string(), {{"lower", "@texture"}, {"upper", "@texture"}});
    bl::runtime::tickTexturePacks();
    for (const auto& [table, original] : originals) loadHook(original, nullptr);
    loadHook(restoredItem2, nullptr);
    for (const auto& [table, original] : originals)
        assert(static_cast<Asset*>(static_cast<Asset*>(original)->value)->width == 48);
    bl::runtime::configureTexturePacks(root.string(), {}); bl::runtime::tickTexturePacks();
    for (const auto& [table, original] : originals) assert(static_cast<Asset*>(original)->value == original);
    assert(static_cast<Asset*>(restoredItem2)->value == restoredItem2);
    assert(handles.empty()); assert(destroyed == 2 * (static_cast<int>(names.size()) + 1));
    assert(installs.size() == 28); // load + layout + 25 draw overloads + End
    Asset inventory, bestiary, npc, lazy, skipped, source;
    inventory.name = "Images/Inventory_Back"; inventory.source = &source;
    bestiary.name = "Images/UI/Bestiary/NPC_3";
    npc.name = "Images/NPC_3";
    lazy.name = "Images\\UI\\Minimap\\Default\\MinimapFrame";
    lazy.value = nullptr; lazy.state = 0;
    skipped.name = "Images/UI/Skipped";
    namedAssets = {&inventory, &bestiary, &bestiary, &npc};
    file(root, "named-upper", "Inventory_Back.PNG", "40 40");
    file(root, "named-upper", "UI/Bestiary/NPC_3.png", "corrupt");
    file(root, "named-lower", "UI/Bestiary/NPC_3.png", "25 25");
    file(root, "named-upper", "UI/Minimap/Default/MinimapFrame.png", "200 200");
    file(root, "named-upper", "UI/Skipped.png", "30 30");
    std::filesystem::create_directory_symlink(root / "named-upper/Images/UI", root / "named-upper/Images/Linked");
    bl::runtime::configureTexturePacks(root.string(), {{"named-upper", "@texture"}, {"named-lower", "@texture"}});
    int before = loads;
    bl::runtime::tickTexturePacks();
    assert(loads == before + 5); // inventory, bestiary corrupt+lower, minimap + slot-back preload (variants share one decode)
    assert(static_cast<Asset*>(inventory.value)->width == 40 && inventory.source == &source);
    assert(static_cast<Asset*>(bestiary.value)->width == 25 && npc.value == &npc);
    assert(lazy.value == nullptr && lazy.state == 0);
    std::thread worker([&] { prctl(PR_SET_NAME, "worker", 0, 0, 0); loadHook(&skipped, nullptr); }); worker.join();
    assert(skipped.value == &skipped);
    loadHook(&lazy, nullptr);
    assert(static_cast<Asset*>(lazy.value)->width == 200 && loads == before + 6);
    loadHook(&lazy, nullptr); assert(loads == before + 6);
    // Minimap frame: get_Texture returns the pack texture for the Default
    // frame TextureId, vanilla for any other id.
    assert(installs.size() == 28);
    auto getTexture = reinterpret_cast<void* (*)(void*, const MethodInfo*)>(installs[1].replacement);
    auto fakeId = [](const char* text) {
        auto* id = static_cast<Il2CppString*>(std::calloc(1, sizeof(Il2CppString) + 64 * sizeof(char16_t)));
        id->length = static_cast<int32_t>(std::strlen(text));
        for (int i = 0; i < id->length; ++i) id->chars[i] = text[i];
        return id;
    };
    Asset frameLayout, otherLayout;
    frameLayout.value = reinterpret_cast<Il2CppObject*>(fakeId("Images/UI/Minimap/Default/MinimapFrame"));
    otherLayout.value = reinterpret_cast<Il2CppObject*>(fakeId("Images/UI/Minimap/Default/ShowMiniMap"));
    void* frame = getTexture(&frameLayout, nullptr);
    assert(frame != &vanillaFrame && static_cast<Asset*>(frame)->width == 200);
    assert(getTexture(&otherLayout, nullptr) == &vanillaFrame);
    // Any layout panel the pack names swaps the same way, lazily: first ask
    // queues the decode (vanilla this frame), the tick loads it, then the
    // pack texture is returned.
    Asset inventoryLayout;
    inventoryLayout.value = reinterpret_cast<Il2CppObject*>(fakeId("Images/Inventory_Back"));
    // Slot backs are preloaded, so the first ask already returns the pack.
    void* inventoryBack = getTexture(&inventoryLayout, nullptr);
    assert(inventoryBack != &vanillaFrame && static_cast<Asset*>(inventoryBack)->width == 40);
    // Highlighted/named slot-back variants the pack does not bring alias
    // the same pack's plain back and are preloaded the same way.
    for (const char* id : {"Images/Inventory_BackH", "Images/Inventory_Back2H", "Images/Inventory_Back22H",
                           "Images/Inventory_BackHighlight", "Images/Inventory_BackHighlight22",
                           "Images/Inventory_BackLastSelected", "Images/Inventory_BackPulse",
                           "Images/Inventory_BackHighlightSlot", "Images/Inventory_BackResearch"}) {
        Asset variantLayout;
        variantLayout.value = reinterpret_cast<Il2CppObject*>(fakeId(id));
        void* variant = getTexture(&variantLayout, nullptr);
        assert(variant != &vanillaFrame && static_cast<Asset*>(variant)->width == 40);
    }
    bl::runtime::configureTexturePacks(root.string(), {}); bl::runtime::tickTexturePacks();
    assert(inventory.value == &inventory && inventory.source == &source);
    assert(bestiary.value == &bestiary && lazy.value == nullptr && lazy.state == 0 && handles.empty());
    // Frame texture dropped with the packs: get_Texture is vanilla again.
    assert(getTexture(&frameLayout, nullptr) == &vanillaFrame);
    namedAssets.clear();
    // Exact highlighted file wins its own variant; a missing numbered
    // variant aliases the same pack's plain counterpart of the same slot
    // kind before the generic back.
    file(root, "slot-exact", "Inventory_Back.png", "40 40");
    file(root, "slot-exact", "Inventory_Back2.png", "41 41");
    file(root, "slot-exact", "Inventory_Back2H.png", "42 42");
    bl::runtime::configureTexturePacks(root.string(), {{"slot-exact", "@texture"}});
    bl::runtime::tickTexturePacks();
    const auto layoutWidth = [&](const char* id) {
        Asset layout;
        layout.value = reinterpret_cast<Il2CppObject*>(fakeId(id));
        return static_cast<Asset*>(getTexture(&layout, nullptr))->width;
    };
    assert(layoutWidth("Images/Inventory_Back2H") == 42);       // exact H file
    assert(layoutWidth("Images/Inventory_BackHighlight2") == 41); // plain counterpart
    assert(layoutWidth("Images/Inventory_Back3H") == 40);       // generic plain
    assert(layoutWidth("Images/Inventory_BackResearch") == 40); // named variant
    bl::runtime::configureTexturePacks(root.string(), {}); bl::runtime::tickTexturePacks();
    assert(handles.empty());
    // HUD aliases: upper brings only Classic Heart + Fancy Star_Fill, lower
    // brings the exact files for the other styles. Upper still wins every
    // slot (pack priority), exact file wins inside the same pack.
    Asset heart, heartFill, hpFill, mana, starFill, mpFill;
    heart.name = "Images/Heart";
    heartFill.name = "Images/UI/PlayerResourceSets/FancyClassic/Heart_Fill";
    hpFill.name = "Images/UI/PlayerResourceSets/HorizontalBars/HP_Fill";
    mana.name = "Images/Mana";
    starFill.name = "Images/UI/PlayerResourceSets/FancyClassic/Star_Fill";
    mpFill.name = "Images/UI/PlayerResourceSets/HorizontalBars/MP_Fill";
    namedAssets = {&heart, &heartFill, &hpFill, &mana, &starFill, &mpFill};
    file(root, "hud-upper", "Heart.png", "22 20");
    file(root, "hud-upper", "UI/PlayerResourceSets/FancyClassic/Star_Fill.png", "24 24");
    file(root, "hud-lower", "UI/PlayerResourceSets/FancyClassic/Heart_Fill.png", "26 24");
    file(root, "hud-lower", "UI/PlayerResourceSets/HorizontalBars/HP_Fill.png", "30 10");
    file(root, "hud-lower", "Mana.png", "20 20");
    file(root, "hud-lower", "UI/PlayerResourceSets/HorizontalBars/MP_Fill.png", "32 10");
    bl::runtime::configureTexturePacks(root.string(), {{"hud-upper", "@texture"}, {"hud-lower", "@texture"}});
    bl::runtime::tickTexturePacks();
    assert(static_cast<Asset*>(heart.value)->width == 22);
    assert(static_cast<Asset*>(heartFill.value)->width == 22); // alias beats lower exact
    assert(static_cast<Asset*>(hpFill.value)->width == 22);
    assert(static_cast<Asset*>(mana.value)->width == 24);      // Star_Fill feeds Classic
    assert(static_cast<Asset*>(starFill.value)->width == 24);
    assert(static_cast<Asset*>(mpFill.value)->width == 24);
    bl::runtime::configureTexturePacks(root.string(), {}); bl::runtime::tickTexturePacks();
    assert(heart.value == &heart && heartFill.value == &heartFill && mana.value == &mana && handles.empty());
    // Same pack with two styles: the exact file wins its own style.
    file(root, "hud-both", "Heart.png", "22 20");
    file(root, "hud-both", "UI/PlayerResourceSets/FancyClassic/Heart_Fill.png", "26 24");
    bl::runtime::configureTexturePacks(root.string(), {{"hud-both", "@texture"}});
    bl::runtime::tickTexturePacks();
    assert(static_cast<Asset*>(heart.value)->width == 22);
    assert(static_cast<Asset*>(heartFill.value)->width == 26);
    assert(static_cast<Asset*>(hpFill.value)->width == 22); // Classic preferred as alias source
    assert(mana.value == &mana && starFill.value == &starFill && mpFill.value == &mpFill);
    bl::runtime::configureTexturePacks(root.string(), {}); bl::runtime::tickTexturePacks();
    assert(handles.empty() && installs.size() == 28); // load + layout + draw/end 26
    namedAssets.clear();
    for (auto& [name, f] : fields) { if (!f.array) continue; for (int i = 0; i < 4; ++i) delete static_cast<Asset*>(data(f)[i]); std::free(f.array); }
    std::filesystem::remove_all(root);
    std::puts("texturepacks: routing, priority, corrupt fallback, bounds, isolation, reload, restore, GC handles, HUD aliases, minimap frame and layout panels: OK");
}
