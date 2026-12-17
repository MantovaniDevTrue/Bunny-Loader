using System;
using System.Collections.Generic;
using Microsoft.Xna.Framework;
using Terraria.Audio;
using Terraria.ModLoader.Core;
using Terraria.UI;

namespace Terraria.GameContent.UI.Elements;

public partial class UIItemSlot
{
    const float DragThresholdPx = 10f;
    const long LongPressMs = 400;
    const long VisibleValidMs = 250;

    static readonly List<WeakReference<UIItemSlot>> visibleSlots = new();
    static readonly object visibleGate = new();
    static bool nativeWasDown;
    static UIItemSlot? dragOrigin;
    static bool dragReleasePending;

    bool pressInside;
    bool pressConsumed;
    bool draggingFromSlot;
    bool movedOutside;
    float pressX, pressY;
    long pressStartMs;
    long visibleUntilMs;

    long registeredUntilMs;

    void RegisterVisible()
    {
        long now = Environment.TickCount64;
        visibleUntilMs = now + VisibleValidMs;
        UIInput.EnsureHooked();
        // Já registrado e ainda válido: só renova, sem varrer a lista
        // (grade com muitos slots desenhando todo frame).
        if (now < registeredUntilMs) return;
        registeredUntilMs = visibleUntilMs;
        lock (visibleGate)
        {
            foreach (WeakReference<UIItemSlot> weak in visibleSlots)
                if (weak.TryGetTarget(out UIItemSlot? slot) && slot == this)
                    return;
            visibleSlots.Add(new WeakReference<UIItemSlot>(this));
        }
    }

    static List<UIItemSlot> VisibleSlots()
    {
        long now = Environment.TickCount64;
        var slots = new List<UIItemSlot>();
        lock (visibleGate)
        {
            for (int i = visibleSlots.Count - 1; i >= 0; i--)
            {
                if (!visibleSlots[i].TryGetTarget(out UIItemSlot? slot) || now > slot.visibleUntilMs)
                {
                    visibleSlots.RemoveAt(i);
                    // Janela fechou/desativou: seleção não ressuscita
                    // quando o slot voltar a desenhar.
                    if (slot != null && SelectedSlot() == slot) ClearSelection();
                }
                else
                    slots.Add(slot);
            }
        }
        return slots;
    }

    // Chamado pelo UIInput no hook de DrawInterface, ANTES do desenho
    // nativo da interface (que é quem resolve o drop do inventário).
    internal static void ProcessBeforeNativeInterface()
    {
        try
        {
            List<UIItemSlot> slots = VisibleSlots();
            bool down = Main.mouseLeft;
            var point = new Vector2(Main.mouseX, Main.mouseY);
            if (down && !nativeWasDown)
            {
                bool anyInside = false;
                foreach (UIItemSlot slot in slots)
                {
                    slot.Press(point);
                    anyInside |= slot.pressInside;
                }
                // Tocar fora (inventário nativo, outra janela, mundo)
                // limpa a seleção: as informações do outro toque mandam.
                if (!anyInside) ClearSelection();
            }
            else if (down)
            {
                foreach (UIItemSlot slot in slots) slot.Hold(point);
            }
            else if (!down && nativeWasDown)
            {
                Release(point, slots);
            }
            nativeWasDown = down;
        }
        catch (Exception e) { ItemHooks.Report("UIItemSlot (gesture)", e); }
    }

    // Chamado depois do desenho nativo: se o arrasto saiu deste slot e
    // foi solto fora dele, o inventário nativo já colocou/trocou/juntou.
    // O que sobrou na mão (item trocado ou resto de stack) volta pra
    // origem, como num slot comum; se o jogo não colocou em lugar
    // nenhum, o item inteiro volta pra origem em vez de ficar perdido
    // na mão. Nada some e nada duplica: é sempre o mesmo mouseItem.
    internal static void ProcessAfterNativeInterface()
    {
        if (!dragReleasePending) return;
        dragReleasePending = false;
        UIItemSlot? origin = dragOrigin;
        dragOrigin = null;
        if (origin == null) return;
        try { origin.ReturnLeftover(); }
        catch (Exception e) { ItemHooks.Report("UIItemSlot (drop return)", e); }
    }

    void ReturnLeftover()
    {
        Item hand = Normalize(Main.mouseItem);
        if (hand.IsAir) return;
        Item slot = Item;
        if (!slot.IsAir && !Item.CanStack(slot, hand)) return; // fica na mão
        if (Interact()) SoundEngine.PlaySound(12);
    }

    void Press(Vector2 point)
    {
        pressInside = ContainsPoint(point);
        pressConsumed = false;
        draggingFromSlot = false;
        movedOutside = false;
        pressX = point.X;
        pressY = point.Y;
        pressStartMs = Environment.TickCount64;
        // Toque seleciona e mostra as informações, igual ao inventário
        // nativo: o item não sai do slot por tocar. Com item já na mão
        // o toque é pra colocar/trocar/juntar (resolvido ao soltar),
        // então a seleção só muda no fim do gesto.
        if (pressInside && Normalize(Main.mouseItem).IsAir)
        {
            if (Item.IsAir) ClearSelection();
            else Select();
        }
        else if (pressInside)
        {
            ClearSelection();
        }
    }

    void Hold(Vector2 point)
    {
        if (!pressInside) return;
        if (!ContainsPoint(point)) movedOutside = true;
        if (pressConsumed) return;

        long now = Environment.TickCount64;
        if (now - pressStartMs >= LongPressMs && Normalize(Main.mouseItem).IsAir && TakeHalf())
        {
            ClearSelection();
            pressConsumed = true;
            draggingFromSlot = true;
            dragOrigin = this;
            SoundEngine.PlaySound(12);
            return;
        }

        float dx = point.X - pressX, dy = point.Y - pressY;
        bool dragging = movedOutside || dx * dx + dy * dy > DragThresholdPx * DragThresholdPx;
        if (!dragging) return;
        // Arrastar pra fora pega o item na hora, igual ao inventário
        // nativo: soltar sobre um slot do inventário coloca/troca/junta
        // pelo caminho do jogo. Com item já na mão, o arrasto é dele e
        // este slot não interfere.
        if (!Normalize(Main.mouseItem).IsAir || Item.IsAir || !AllowTake) return;
        if (Interact())
        {
            ClearSelection();
            pressConsumed = true;
            draggingFromSlot = true;
            dragOrigin = this;
            SoundEngine.PlaySound(12);
        }
    }

    static void Release(Vector2 point, List<UIItemSlot> slots)
    {
        UIItemSlot? target = null;
        foreach (UIItemSlot slot in slots)
            if (slot.ContainsPoint(point))
                target = slot; // último desenhado fica por cima

        UIItemSlot? origin = dragOrigin;

        if (target != null && target.pressInside && !target.pressConsumed)
        {
            // Toque no slot (sem arrastar pra fora): com a mão vazia só
            // seleciona e mostra as informações — tocar de novo no
            // mesmo slot não manda o item pro inventário. Com item na
            // mão, o toque coloca/troca/junta, como tocar num slot do
            // inventário segurando um item.
            if (Normalize(Main.mouseItem).IsAir)
            {
                if (target.Item.IsAir) ClearSelection();
                else target.Select();
            }
            else if (target.Interact())
            {
                SoundEngine.PlaySound(12);
                // Colocou e a mão esvaziou: o slot fica selecionado
                // mostrando o item que acabou de entrar. Troca/resto
                // na mão limpa, quem manda é o item da mão.
                if (Normalize(Main.mouseItem).IsAir && !target.Item.IsAir) target.Select();
                else ClearSelection();
            }
            dragOrigin = null;
        }
        else if (target != null && !(target.pressInside && target.pressConsumed))
        {
            // Soltou um arrasto (do inventário ou de outro slot) aqui.
            bool changed = target.Interact();
            if (changed)
            {
                SoundEngine.PlaySound(12);
                if (origin != null && origin != target)
                {
                    // Arrastou de um slot de mod pra outro: troca/resto
                    // volta pro slot de origem na hora. Origem
                    // fechou/desativou no meio: resto fica na mão, não
                    // some dentro de mod fechado.
                    if (slots.Contains(origin)) origin.ReturnLeftover();
                    dragOrigin = null;
                }
                if (Normalize(Main.mouseItem).IsAir && !target.Item.IsAir) target.Select();
                else ClearSelection();
            }
            else if (origin != null && origin != target)
            {
                // Não aceitou: o item volta inteiro pra origem.
                if (slots.Contains(origin)) origin.ReturnLeftover();
                dragOrigin = null;
            }
        }
        else if (origin != null && slots.Contains(origin) && (origin.movedOutside || !origin.ContainsPoint(point)))
        {
            // Soltou fora do slot de origem: deixa o inventário nativo
            // resolver neste frame e confere o resto depois do desenho.
            dragReleasePending = true;
        }
        else if (origin != null && !slots.Contains(origin))
        {
            // Janela fechou/desativou no meio do arrasto: o inventário
            // nativo ainda pode colocar; o resto fica na mão.
            dragOrigin = null;
        }
        else
        {
            // Soltou dentro da origem depois de pegar (toque longo ou
            // arrasto curto): o item fica na mão, pra tocar e colocar.
            dragOrigin = null;
        }

        foreach (UIItemSlot slot in slots)
        {
            slot.pressInside = false;
            slot.pressConsumed = false;
            slot.draggingFromSlot = false;
            slot.movedOutside = false;
        }
    }
}
