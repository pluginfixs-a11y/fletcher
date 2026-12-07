package fletcher.mixin;

import net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.WindCharge;
import net.minecraft.world.level.ExplosionDamageCalculator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Приватный калькулятор {@code WindCharge}. В базовом {@code AbstractWindCharge} лежит другой:
 * тот же взрыв, но отбрасывание 1.0 вместо 1.22, поэтому брать надо именно этот.
 */
@Mixin(WindCharge.class)
public interface WindChargeInvoker {
	@Accessor("EXPLOSION_DAMAGE_CALCULATOR")
	static ExplosionDamageCalculator fletcher$windCalculator() {
		throw new AssertionError();
	}
}
