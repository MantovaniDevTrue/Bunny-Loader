using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Terraria.ModLoader.Core;
using Terraria.UI;

namespace Terraria.GameContent.UI.Elements;

public partial class UIItemSlot
{
    public override void Update(GameTime gameTime)
    {
        base.Update(gameTime);
        UIInput.SlotVisible();
        RegisterVisible();
    }

    protected override void DrawSelf(SpriteBatch spriteBatch)
    {
        try { DrawSlot(spriteBatch); }
        catch (Exception e) { ItemHooks.Report("UIItemSlot.Draw", e); }
    }

    Item placeholderItem;
    int placeholderType;

    void DrawSlot(SpriteBatch spriteBatch)
    {
        RegisterVisible();
        // Janela que desenha sem Update (layer próprio) também mantém
        // o botão do inventário liberado enquanto o slot está visível.
        UIInput.SlotVisible();
        CalculatedStyle d = GetDimensions();
        if (!float.IsFinite(d.X) || !float.IsFinite(d.Y) || !float.IsFinite(d.Width) || !float.IsFinite(d.Height)
            || d.Width <= 0f || d.Height <= 0f)
            return;
        var rect = new Rectangle((int)d.X, (int)d.Y, (int)d.Width, (int)d.Height);
        Item item = Item;
        if (item.IsAir && IsSelected) ClearSelection();
        Item hand = Normalize(Main.mouseItem);
        Color color = BackgroundColor ?? Main.inventoryBack;
        // Verde/vermelho só com o arrasto por cima deste slot: é o
        // sinal de "soltar aqui coloca" / "aqui não aceita".
        if (!hand.IsAir && ContainsPoint(new Vector2(Main.mouseX, Main.mouseY)))
            color = AllowPlace && Accepts(hand) ? new Color(90, 200, 90, 200) : new Color(200, 80, 80, 200);
        Texture2D back = TextureAssets.InventoryBack.Value;
        if (!back.IsNull) spriteBatch.Draw(back, rect, color);
        var center = new Vector2(d.X + d.Width / 2f, d.Y + d.Height / 2f);
        if (!item.IsAir)
        {
            ItemSlot.DrawItemIcon(item, 0, spriteBatch, center, d.Width / 52f, 32f, Color.White);
            if (item.stack > 1)
                Utils.DrawBorderString(spriteBatch, item.stack.ToString(),
                    new Vector2(d.X + 6f, d.Y + d.Height - 22f), Color.White, d.Width / 52f);
            // Selecionado pelo toque: destaque na borda e informações
            // do item visíveis até tocar fora ou arrastar — igual ao
            // slot selecionado do inventário nativo. Tooltip só com a
            // mão vazia: arrastando outro item por cima, quem manda no
            // hover é o item da mão.
            if (IsSelected)
            {
                Texture2D pixel = TextureAssets.MagicPixel.Value;
                if (!pixel.IsNull)
                {
                    var border = new Color(255, 220, 90, 255);
                    int t = 3;
                    spriteBatch.Draw(pixel, new Rectangle(rect.X, rect.Y, rect.Width, t), border);
                    spriteBatch.Draw(pixel, new Rectangle(rect.X, rect.Bottom - t, rect.Width, t), border);
                    spriteBatch.Draw(pixel, new Rectangle(rect.X, rect.Y, t, rect.Height), border);
                    spriteBatch.Draw(pixel, new Rectangle(rect.Right - t, rect.Y, t, rect.Height), border);
                }
            }
            if (ShowTooltip && hand.IsAir
                && (IsSelected || ContainsPoint(new Vector2(Main.mouseX, Main.mouseY))))
            {
                Main.HoverItem = item;
                Main.mouseText = true;
            }
        }
        else if (PlaceholderItemType > 0)
        {
            if (placeholderType != PlaceholderItemType || placeholderItem.IsNull)
            {
                placeholderType = PlaceholderItemType;
                placeholderItem = new Item();
                placeholderItem.SetDefaults(PlaceholderItemType, default);
            }
            if (!placeholderItem.IsAir)
                ItemSlot.DrawItemIcon(placeholderItem, 0, spriteBatch, center, d.Width / 52f, 32f,
                    new Color(255, 255, 255, 90));
        }
    }
}
