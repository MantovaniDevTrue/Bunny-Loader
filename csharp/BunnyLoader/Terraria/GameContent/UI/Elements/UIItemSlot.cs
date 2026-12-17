using System;
using Microsoft.Xna.Framework.Graphics;
using Terraria.ModLoader.Core;
using Terraria.UI;

namespace Terraria.GameContent.UI.Elements;

/// <summary>
/// Slot de UI ligado ao inventário: arrastar do inventário pra ele e dele
/// pro inventário, trocar, juntar stack. O item mora onde o mod mandar
/// (get/set); o slot só desenha e transfere usando o Main.mouseItem do
/// jogo como fonte única — nunca existe cópia na mão e no slot ao mesmo
/// tempo. Enquanto um slot está visível numa janela com
/// BlockGameTouchControls, o botão do inventário é liberado (andar,
/// mirar e pular continuam bloqueados).
///
/// Semântica de toque igual à do inventário nativo mobile: tocar no
/// slot só seleciona e mostra as informações do item — o item fica
/// parado, e tocar de novo não manda ele pra lugar nenhum. O item só
/// sai do slot arrastando (ou com toque longo, que pega metade do
/// stack pra arrastar). Tocar fora do slot limpa a seleção.
///
/// É um slot de inventário comum, não um slot de acessório/equipamento.
/// Um slot de acessório nativo, bonito e junto dos slots normais do jogo,
/// fica para uma etapa futura.
///
/// O gesto é processado na fase de desenho da interface, antes do
/// inventário nativo desenhar: é nessa fase que o jogo resolve o
/// arrastar-e-soltar dele e devolve para a origem um item solto fora de
/// um slot conhecido. Processar só no Update chegava um
/// frame tarde: o slot ficava verde durante o arrasto, mas ao soltar o
/// jogo já tinha devolvido o item pro inventário e o mouseItem estava
/// vazio. Soltando aqui, antes do desenho nativo, o que sobrar na mão
/// (troca ou resto de stack) ainda volta pra origem pelo caminho do
/// próprio jogo.
/// </summary>
public partial class UIItemSlot : UIElement
{
    readonly Func<Item> getItem;
    readonly Action<Item> setItem;

    public UIItemSlot(Func<Item> getItem, Action<Item> setItem)
    {
        this.getItem = getItem ?? throw new ArgumentNullException(nameof(getItem));
        this.setItem = setItem ?? throw new ArgumentNullException(nameof(setItem));
        Width.Set(52f, 0f);
        Height.Set(52f, 0f);
        MinWidth.Set(52f, 0f);
        MinHeight.Set(52f, 0f);
    }

    public UIItemSlot(Item[] items, int index)
        : this(CheckedItems(items, index), index, true) { }

    static Item[] CheckedItems(Item[] items, int index)
    {
        if (items == null) throw new ArgumentNullException(nameof(items));
        if ((uint)index >= (uint)items.Length)
            throw new ArgumentOutOfRangeException(nameof(index), index, "UIItemSlot index is outside the items array");
        return items;
    }

    // Construtor auxiliar: valida antes de capturar o array, pra erro
    // de uso sair nomeado na criação e não no meio de um arrasto.
    UIItemSlot(Item[] items, int index, bool validated)
        : this(() => items[index], item => items[index] = item) { }

    public Item Item
    {
        get => SafeGet();
        set => TrySet(Normalize(value), SafeGet());
    }

    public bool IsEmpty => Item.IsAir;

    public Func<Item, bool>? CanAcceptItem { get; set; }

    int maxStack;
    public int MaxStack
    {
        get => maxStack;
        set => maxStack = Math.Max(0, value);
    }
    public bool AllowPlace { get; set; } = true;
    public bool AllowTake { get; set; } = true;
    public bool AllowSwap { get; set; } = true;
    public bool ShowTooltip { get; set; } = true;

    /// <summary>
    /// Fundo do slot. Null usa o fundo de inventário do jogo
    /// (Main.inventoryBack), como um slot comum.
    /// </summary>
    public Color? BackgroundColor { get; set; }

    /// <summary>
    /// Tipo de item desenhado apagado quando o slot está vazio, pra
    /// indicar o que ele aceita (ex.: só minério). 0 = sem placeholder.
    /// Não é um item de verdade: não dá pra pegar nem conta como conteúdo.
    /// </summary>
    public int PlaceholderItemType { get; set; }




    /// <summary>
    /// Slot selecionado pelo toque: fica destacado e mostrando as
    /// informações do item até tocar fora, arrastar o item ou o slot
    /// sair da tela. Só um slot de mod fica selecionado por vez.
    /// </summary>
    public bool IsSelected => SelectedSlot() == this;

    public void Select()
    {
        if (Item.IsAir) { if (IsSelected) ClearSelection(); return; }
        selectedSlot = new WeakReference<UIItemSlot>(this);
    }

    public static void ClearSelection() => selectedSlot = null;

    static WeakReference<UIItemSlot>? selectedSlot;

    static UIItemSlot? SelectedSlot() =>
        selectedSlot != null && selectedSlot.TryGetTarget(out UIItemSlot? slot) ? slot : null;

    public event Action<Item, Item>? OnItemChanged;
    public event Action<Item>? OnItemPlaced;
    public event Action<Item>? OnItemTaken;

    static Item Normalize(Item item)
    {
        try
        {
            if (item.IsNull) return new Item();
            if (!item.IsAir && item.stack <= 0) item.TurnToAir();
            return item;
        }
        catch (Exception e)
        {
            ItemHooks.Report("UIItemSlot.Normalize", e);
            return new Item();
        }
    }

    // Callback do mod nunca derruba o jogo nem some/duplica item:
    // get que lança lê como vazio (log nomeado), set que lança aborta
    // a transferência e tenta restaurar o valor anterior.
    Item SafeGet()
    {
        try { return Normalize(getItem()); }
        catch (Exception e)
        {
            ItemHooks.Report("UIItemSlot.getItem", e);
            return new Item();
        }
    }

    bool TrySet(Item value, Item rollback)
    {
        try
        {
            setItem(value);
            return true;
        }
        catch (Exception e)
        {
            ItemHooks.Report("UIItemSlot.setItem", e);
            try { setItem(rollback); }
            catch (Exception e2) { ItemHooks.Report("UIItemSlot.setItem (rollback)", e2); }
            return false;
        }
    }

    static Item? SafeClone(Item item)
    {
        try
        {
            Item clone = item.Clone();
            return clone.IsNull ? null : Normalize(clone);
        }
        catch (Exception e)
        {
            ItemHooks.Report("UIItemSlot.Clone", e);
            return null;
        }
    }

    int Limit(Item item)
    {
        int limit = item.maxStack > 0 ? item.maxStack : 1;
        if (MaxStack > 0) limit = Math.Min(limit, MaxStack);
        return Math.Max(1, limit);
    }

    // O desenho pergunta Accepts todo frame com o arrasto por cima;
    // cachear por ponteiro+tipo+stack evita clone+callback a 60/s.
    nint acceptsPointer;
    int acceptsType, acceptsStack;
    bool acceptsResult;

    bool Accepts(Item item)
    {
        if (item.IsAir) return true;
        if (CanAcceptItem == null) return true;
        if (item.Pointer == acceptsPointer && item.type == acceptsType && item.stack == acceptsStack)
            return acceptsResult;
        // Cópia pro callback: ele não pode mutar o item da mão/slot.
        Item? probe = SafeClone(item);
        bool result;
        if (probe == null) result = false;
        else
        {
            try { result = CanAcceptItem(probe.Value); }
            catch (Exception e) { ItemHooks.Report("UIItemSlot.CanAcceptItem", e); result = false; }
        }
        acceptsPointer = item.Pointer;
        acceptsType = item.type;
        acceptsStack = item.stack;
        acceptsResult = result;
        return result;
    }

    void Changed(Item before, Item after)
    {
        // Cada handler isolado e com cópias: callback que lança ou
        // muta o item não afeta a transferência já feita nem os outros.
        Item beforeCopy = SafeClone(before) ?? new Item();
        Item afterCopy = SafeClone(after) ?? new Item();
        try { OnItemChanged?.Invoke(beforeCopy, afterCopy); }
        catch (Exception e) { ItemHooks.Report("UIItemSlot.OnItemChanged", e); }
        try
        {
            if (!after.IsAir && (before.IsAir || before.type != after.type)) OnItemPlaced?.Invoke(afterCopy);
        }
        catch (Exception e) { ItemHooks.Report("UIItemSlot.OnItemPlaced", e); }
        try
        {
            if (!before.IsAir && after.IsAir) OnItemTaken?.Invoke(beforeCopy);
        }
        catch (Exception e) { ItemHooks.Report("UIItemSlot.OnItemTaken", e); }
    }

    // Transferência atômica: valida tudo antes de escrever qualquer coisa.
}
