class GlobalProjectileLoader {
    static #aiWanted = false;

    // Marca o tipo quando algum Global com PreAI/AI/PostAI se aplica a ele (o
    // AppliesToEntity já rodou: por tipo, ou por entidade com
    // InstancePerEntity). A marca é por tipo e não sai: se um Global se aplica
    // só a algumas entidades do tipo, as outras entram no JS e o registro
    // filtra lá dentro, como antes.
    static #MarkAI(registry, p) {
        const type = p.type;
        if (bl.hookMarks.has('gproj.AI', type)) return;
        if (registry.For(p, 'PreAI').length || registry.For(p, 'AI').length || registry.For(p, 'PostAI').length) {
            bl.hookMarks.set('gproj.AI', type);
        }
    }

    static Hook(cls) {
        const Pr = Terraria.Projectile;
        const registry = globalProjectiles;
        const has = (name) => Hooks.Overrides(cls, GlobalProjectile, name);

        if (has('NetSend') || has('NetReceive')) ModNet.InstallEntity(27);
        ProjectileLoader.HookGlobal(cls);

        const wantsAI = has('PreAI') || has('AI') || has('PostAI');
        if (wantsAI) GlobalProjectileLoader.#aiWanted = true;

        if (has('SetDefaults') || registry.cached || wantsAI) Hooks.Once('gproj.SetDefaults', () => {
            Pr['void SetDefaults(int Type)'].hook((original, p, type) => {
                original(p, type);
                if (!(p.type > 0)) return;

                if (registry.cached) registry.Attach(p, true);
                DamageClassLoader.Defaulting(p, () => registry.Each(p, 'SetDefaults', (g) => g.SetDefaults(p)));
                if (GlobalProjectileLoader.#aiWanted) GlobalProjectileLoader.#MarkAI(registry, p);
            });
        });

        if (has('OnSpawn')) Hooks.Once('gproj.OnSpawn', () => {
            Pr['int NewProjectile(IEntitySource spawnSource, float X, float Y, float SpeedX, float SpeedY, int Type, int Damage, float KnockBack, int Owner, float ai0, float ai1, float ai2, NewProjectileModifier modifer)'].hook(
                (original, source, x, y, sx, sy, type, damage, knockBack, owner, ai0, ai1, ai2, modifier) => {
                    const i = original(source, x, y, sx, sy, type, damage, knockBack, owner, ai0, ai1, ai2, modifier);
                    if (i < 0 || i >= 1000) return i;

                    const p = Terraria.Main.projectile[i];
                    if (p.active) registry.Call(p, 'OnSpawn', source);
                    return i;
                });
        });

        // Só os tipos marcados no SetDefaults (#MarkAI) entram no JS. Antes o
        // hook não tinha filtro: um único Global com PostAI e um
        // AppliesToEntity estreito fazia todo projétil do jogo, até os do
        // vanilla, atravessar para o JS em toda atualização.
        if (wantsAI) Hooks.Once('gproj.AI', () => {
            Pr['void AI()'].hook((original, p) => {
                if (registry.AllCall(p, 'PreAI')) {
                    original(p);
                    registry.Call(p, 'AI');
                }
                registry.Call(p, 'PostAI');
            }, { minType: 1, marks: 'gproj.AI' });
        });

        CombatLoader.WantProjectile(cls, GlobalProjectile);
    }
}
