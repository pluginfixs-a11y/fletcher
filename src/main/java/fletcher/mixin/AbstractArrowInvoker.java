package fletcher.mixin;

import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Приватные методы и поле {@code AbstractArrow}, которые нужны миксину стрелы. */
@Mixin(AbstractArrow.class)
public interface AbstractArrowInvoker {
	@Invoker("setPierceLevel")
	void fletcher$setPierceLevel(byte level);

	@Accessor("baseDamage")
	double fletcher$getBaseDamage();

	@Accessor("baseDamage")
	void fletcher$setBaseDamage(double value);
}
