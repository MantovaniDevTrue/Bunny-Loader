using System;

namespace Terraria.GameContent.UI.Elements;

public partial class UIItemSlot
{
    /// <summary>
    /// Manda o item do slot pro inventário do jogador; o que não couber
    /// fica no slot. Chamável pelo mod (ex.: botão "guardar tudo" da
    /// janela); nenhum gesto de toque faz isso sozinho.
    /// </summary>
    public bool TryTransferToInventory() => TransferToInventory();
    // Retorna true se algo mudou.
    internal bool Interact()
    {
        Item slot = Item;
        // Snapshot antes de mutar: eventos recebem o antes de verdade,
        // inclusive em junção de stack (slot.stack muda no mesmo objeto).
        Item before = SafeClone(slot) ?? new Item();
        Item hand = Normalize(Main.mouseItem);
        if (slot.Pointer != 0 && slot.Pointer == hand.Pointer) return false; // aliasing do mod

        if (hand.IsAir)
        {
            if (slot.IsAir || !AllowTake) return false;
            if (!TrySet(new Item(), slot)) return false;
            Main.mouseItem = slot;
            Changed(before, new Item());
            return true;
        }
        if (!AllowPlace || !Accepts(hand)) return false;

        if (slot.IsAir)
        {
            int move = Math.Min(hand.stack, Limit(hand));
            if (move == hand.stack)
            {
                if (!TrySet(hand, slot)) return false;
                Main.mouseItem = new Item();
            }
            else
            {
                Item? placed = SafeClone(hand);
                if (placed == null) return false;
                Item placedItem = placed.Value;
                placedItem.stack = move;
                placedItem.favorited = false;
                if (!TrySet(placedItem, slot)) return false;
                hand.stack -= move;
                Main.mouseItem = hand;
            }
            Changed(before, Item);
            return true;
        }

        if (Item.CanStack(slot, hand))
        {
            int room = Limit(slot) - slot.stack;
            if (room <= 0) return false;
            int move = Math.Min(room, hand.stack);
            int slotBefore = slot.stack;
            slot.stack += move;
            if (!TrySet(slot, slot))
            {
                slot.stack = slotBefore;
                return false;
            }
            hand.stack -= move;
            if (hand.stack <= 0) hand.TurnToAir();
            Main.mouseItem = hand;
            Changed(before, slot);
            return true;
        }

        if (!AllowTake || !AllowSwap) return false;
        if (hand.stack > Limit(hand)) return false;
        if (!TrySet(hand, slot)) return false;
        Main.mouseItem = slot;
        Changed(before, hand);
        return true;
    }

    internal bool TakeHalf()
    {
        Item slot = Item;
        Item before = SafeClone(slot) ?? new Item();
        if (slot.IsAir || slot.stack <= 1 || !AllowTake) return false;
        if (!Normalize(Main.mouseItem).IsAir) return false;
        int half = (slot.stack + 1) / 2;
        Item? taken = SafeClone(slot);
        if (taken == null) return false;
        Item takenItem = taken.Value;
        takenItem.stack = half;
        takenItem.favorited = false;
        int slotBefore = slot.stack;
        slot.stack -= half;
        if (!TrySet(slot, slot))
        {
            slot.stack = slotBefore;
            return false;
        }
        Main.mouseItem = takenItem;
        Changed(before, slot);
        return true;
    }

    // Manda o item pro inventário; o que não couber fica no slot.
    internal bool TransferToInventory()
    {
        Item slot = Item;
        Item before = SafeClone(slot) ?? new Item();
        if (slot.IsAir || !AllowTake) return false;
        Player player = Main.LocalPlayer;
        if (player.IsNull) return false;
        Item leftover = Normalize(player.GetItem(slot, GetItemSettings.InventoryEntityToPlayerInventorySettings, false));
        if (!TrySet(leftover, leftover))
        {
            // O jogo já moveu o que coube; o resto fica na mão em vez
            // de voltar pro slot e duplicar.
            if (!leftover.IsAir && Normalize(Main.mouseItem).IsAir) Main.mouseItem = leftover;
            return false;
        }
        Changed(before, Item);
        return true;
    }

    // ---- gesto (fase de desenho da interface, ver resumo da classe) ----
}
