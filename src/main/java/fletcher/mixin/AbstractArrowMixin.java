package fletcher.mixin;

import fletcher.FletcherArrows;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.util.Util;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.Containers;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.bee.Bee;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinAi;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Свойства собранной стрелы применяются на сервере: состав стрелы лежит в её стеке
 * ({@code pickupItemStack}), а физика считается сервером.
 * <p>
 * Миксин стоит на общих классах, поэтому работает и на выделенном сервере с ванильными клиентами:
 * клиент эти значения не читает, он только интерполирует позицию, которую присылает сервер.
 * <p>
 * Конструкторы нужны с точными дескрипторами: {@code method = "<init>"} без дескриптора цепляет
 * только первый попавшийся конструктор (в 26.2 — базовый без стека, где ещё нет состава стрелы).
 * <p>
 * Инерция и гравитация кэшируются: {@code getAirDrag} и {@code getDefaultGravity} зовутся каждый тик
 * каждой стрелой, а чтение NBT каждый раз копирует весь compound. Кэш обновляется там же, где
 * применяются свойства. Эффекты при попадании берут готовые числа из тех же полей и навешиваются
 * в {@code doPostHurtEffects} — то есть только когда урон реально прошёл.
 */
@Mixin(AbstractArrow.class)
public abstract class AbstractArrowMixin {
	@Unique
	private float fletcher$drag;
	@Unique
	private double fletcher$gravity;
	@Unique
	private float fletcher$ignite;
	@Unique
	private int fletcher$glow;
	@Unique
	private boolean fletcher$fire;
	@Unique
	private boolean fletcher$breaks;
	@Unique
	private boolean fletcher$explode;
	@Unique
	private boolean fletcher$explodeFire;
	@Unique
	private float fletcher$knockback;
	@Unique
	private int fletcher$slow;
	@Unique
	private boolean fletcher$aqua;
	@Unique
	private boolean fletcher$wind;
	@Unique
	private int fletcher$bounce;
	@Unique
	private boolean fletcher$sonar;
	@Unique
	private boolean fletcher$snow;
	/** База до множителей попадания: после возвращаем, иначе пробой бил бы всё сильнее. */
	@Unique
	private double fletcher$baseBeforeHit;
	@Unique
	private boolean fletcher$damageScaled;
	@Unique
	private boolean fletcher$applied;
	/** Взрыв бьёт сущности вдвое сильнее, не меняя урон по блокам. */
	@Unique
	private static final ExplosionDamageCalculator FLETCHER_EXPLOSION_DAMAGE = new ExplosionDamageCalculator() {
		@Override
		public float getEntityDamageAmount(Explosion explosion, Entity entity, float exposure) {
			return super.getEntityDamageAmount(explosion, entity, exposure)
				* FletcherArrows.EXPLOSION_ENTITY_MULTIPLIER;
		}
	};
	/** Направление полёта в момент удара: ваниль после удара гасит скорость, а отбрасывать надо по нему. */
	@Unique
	private double fletcher$dirX;
	@Unique
	private double fletcher$dirZ;

	@Inject(method = "<init>(Lnet/minecraft/world/entity/EntityType;DDDLnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)V", at = @At("RETURN"))
	private void fletcher$specOnSpawn(CallbackInfo ci) {
		fletcher$applySpec();
	}

	@Inject(method = "<init>(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)V", at = @At("RETURN"))
	private void fletcher$specOnShot(CallbackInfo ci) {
		fletcher$applySpec();
	}

	/** Загрузка из NBT и смена предмета подбора: состав приезжает позже конструктора. */
	@Inject(method = "setPickupItemStack", at = @At("RETURN"))
	private void fletcher$specOnStackChange(ItemStack stack, CallbackInfo ci) {
		fletcher$applySpec();
	}

	@Inject(method = "getAirDrag", at = @At("RETURN"), cancellable = true)
	private void fletcher$airDrag(CallbackInfoReturnable<Float> cir) {
		// в воде ваниль берёт getWaterInertia(), сюда не заходит — подменять нечего
		if (this.fletcher$drag > 0.0F) {
			cir.setReturnValue(this.fletcher$drag);
		}
	}

	/**
	 * Гравитация: {@code Entity.applyGravity()} зовёт {@code getGravity()} → {@code getDefaultGravity()},
	 * то есть подменять надо именно здесь, а не в тике — иначе поедут все сущности мира.
	 */
	@Inject(method = "getDefaultGravity", at = @At("RETURN"), cancellable = true)
	private void fletcher$gravity(CallbackInfoReturnable<Double> cir) {
		if (this.fletcher$gravity > 0.0) {
			cir.setReturnValue(this.fletcher$gravity);
		}
	}

	/**
	 * Порох: взрыв вместо ванильного попадания. Стрела уничтожается, обычный урон и свойства
	 * частей не применяются — взрыв и есть весь эффект.
	 */
	@Inject(method = "onHitEntity", at = @At("HEAD"), cancellable = true)
	private void fletcher$explodeOnEntity(EntityHitResult hit, CallbackInfo ci) {
		if (!this.fletcher$explode) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel)) {
			return;
		}
		fletcher$detonate(hit.getLocation());
		ci.cancel();
	}

	/** Взрыв на 0.8 (гаст — 1.0); огонь — если в составе было горящее древко. */
	@Unique
	private void fletcher$detonate(Vec3 at) {
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel level)) {
			return;
		}
		// источник — сама стрела: kill credit всё равно уходит владельцу через Projectile.getOwner,
		// а стрелок не исключается из урона взрыва; кастомный калькулятор бьёт сущности ×2,
		// не трогая стандартный урон по блокам
		level.explode(self, null, FLETCHER_EXPLOSION_DAMAGE, at.x, at.y, at.z,
			FletcherArrows.EXPLOSION_POWER, this.fletcher$explodeFire, Level.ExplosionInteraction.BLOCK);
		self.discard();
	}

	@Inject(method = "onHitBlock", at = @At("HEAD"), cancellable = true)
	private void fletcher$explodeOnBlock(BlockHitResult hit, CallbackInfo ci) {
		if (!this.fletcher$explode) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel)) {
			return;
		}
		fletcher$detonate(hit.getLocation());
		ci.cancel();
	}

	/**
	 * Ветер: ванильный взрыв ветра вместо попадания — только отбрасывание, без урона и без
	 * разрушения блоков ({@code ExplosionInteraction.TRIGGER}). Калькулятор берётся у самого
	 * {@code WindCharge}: в базовом классе лежит другой, с отбрасыванием 1.0 вместо 1.22.
	 * Порох главнее: подделанная стрела с двумя ключами не должна рвать дважды.
	 */
	@Inject(method = "onHitEntity", at = @At("HEAD"), cancellable = true)
	private void fletcher$windOnEntity(EntityHitResult hit, CallbackInfo ci) {
		if (!this.fletcher$wind || this.fletcher$explode) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel)) {
			return;
		}
		fletcher$burst(hit.getLocation());
		ci.cancel();
	}

	@Inject(method = "onHitBlock", at = @At("HEAD"), cancellable = true)
	private void fletcher$windOnBlock(BlockHitResult hit, CallbackInfo ci) {
		if (!this.fletcher$wind || this.fletcher$explode) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel)) {
			return;
		}
		fletcher$burst(hit.getLocation());
		ci.cancel();
	}

	@Unique
	private void fletcher$burst(Vec3 at) {
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel level)) {
			return;
		}
		level.explode(self, null, WindChargeInvoker.fletcher$windCalculator(), at.x, at.y, at.z,
			1.2F, false, Level.ExplosionInteraction.TRIGGER,
			ParticleTypes.GUST_EMITTER_SMALL, ParticleTypes.GUST_EMITTER_LARGE, WeightedList.of(),
			SoundEvents.WIND_CHARGE_BURST);
		self.discard();
	}

	/**
	 * Слизь: отскок от блока вместо застревания. Вектор отражается по нормали грани
	 * ({@code v' = v - 2(v·n)n}) и теряет 30% скорости; стрелу выносит на 0.05 из блока, иначе
	 * следующий тик увидит её внутри коллизии и всё равно воткнёт. Когда отскоки кончились,
	 * работает ванильное застревание — включая звук и подбираемость.
	 * <p>
	 * Железный наконечник главнее: он ломает блок и расходуется, поэтому с ним отскока нет.
	 * <p>
	 * ponytail: остаток отскоков живёт только в поле миксина; после выгрузки/загрузки чанка
	 * {@code applySpec} снова прочтёт «2» из стека. Стрела в полёте чанк не переживает, а
	 * воткнувшаяся теряет счётчик только если блок под ней исчезнет. Правится записью остатка
	 * в {@code getPickupItemStackOrigin()} в том же месте, где декремент.
	 */
	@Inject(method = "onHitBlock", at = @At("HEAD"), cancellable = true)
	private void fletcher$ricochet(BlockHitResult hit, CallbackInfo ci) {
		if (this.fletcher$bounce <= 0 || this.fletcher$explode || this.fletcher$wind || this.fletcher$breaks) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel)) {
			return;
		}
		Direction direction = hit.getDirection();
		Vec3 normal = new Vec3(direction.getStepX(), direction.getStepY(), direction.getStepZ());
		Vec3 motion = self.getDeltaMovement();
		Vec3 bounced = motion.subtract(normal.scale(2.0 * motion.dot(normal)))
			.scale(FletcherArrows.BOUNCE_KEEP);
		if (bounced.lengthSqr() < 1.0E-4) {
			return;
		}
		this.fletcher$bounce--;
		self.setPos(hit.getLocation().add(normal.scale(0.05)));
		self.setDeltaMovement(bounced);
		// ваниль гасит крит при касании блока; отскок — тоже касание
		self.setCritArrow(false);
		self.playSound(SoundEvents.ARROW_HIT, 1.0F, 1.2F / (self.getRandom().nextFloat() * 0.2F + 0.9F));
		ci.cancel();
	}

	/** Призмарин: в воде инерция 1.0 вместо ванильных 0.6 — стрела не тормозит. */
	@Inject(method = "getWaterInertia", at = @At("RETURN"), cancellable = true)
	private void fletcher$waterInertia(CallbackInfoReturnable<Float> cir) {
		if (this.fletcher$aqua) {
			cir.setReturnValue(1.0F);
		}
	}

	/**
	 * Множители урона до его расчёта: призмарин ×1.5 по водным, ближний выстрел ×0.5, если цель
	 * ближе 3 блоков к стрелку-игроку. База возвращается после попадания, иначе пробой нёс бы
	 * множитель дальше по линии. Взрыв и ветер попадание заменяют — там множителей нет.
	 * <p>
	 * Ближнее правило не наше свойство стрелы: оно действует на любую стрелу игрока, включая
	 * ванильную, поэтому проверка владельца стоит вне {@code fletcher$aqua}.
	 */
	@Inject(method = "onHitEntity", at = @At("HEAD"))
	private void fletcher$scaleDamage(EntityHitResult hit, CallbackInfo ci) {
		if (this.fletcher$explode || this.fletcher$wind) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel)) {
			return;
		}
		Entity target = hit.getEntity();
		double multiplier = 1.0;
		if (this.fletcher$aqua && target.is(EntityTypeTags.AQUATIC)) {
			multiplier *= FletcherArrows.AQUA_DAMAGE_MULTIPLIER;
		}
		Entity owner = self.getOwner();
		if (owner instanceof Player && owner.distanceToSqr(target) < 9.0) {
			multiplier *= FletcherArrows.CLOSE_RANGE_MULTIPLIER;
		}
		if (multiplier == 1.0) {
			return;
		}
		AbstractArrowInvoker arrow = (AbstractArrowInvoker) (Object) this;
		this.fletcher$baseBeforeHit = arrow.fletcher$getBaseDamage();
		arrow.fletcher$setBaseDamage(this.fletcher$baseBeforeHit * multiplier);
		this.fletcher$damageScaled = true;
	}

	@Inject(method = "onHitEntity", at = @At("RETURN"))
	private void fletcher$restoreDamage(EntityHitResult hit, CallbackInfo ci) {
		if (!this.fletcher$damageScaled) {
			return;
		}
		this.fletcher$damageScaled = false;
		((AbstractArrowInvoker) (Object) this).fletcher$setBaseDamage(this.fletcher$baseBeforeHit);
	}

	/** Сонар: подсветить цель и всех мобов в 8 блоках от точки попадания. */
	@Inject(method = "onHitEntity", at = @At("RETURN"))
	private void fletcher$sonarOnEntity(EntityHitResult hit, CallbackInfo ci) {
		if (!this.fletcher$sonar) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel level)) {
			return;
		}
		fletcher$ping(level, hit.getEntity().position(), hit.getEntity());
	}

	@Inject(method = "onHitBlock", at = @At("RETURN"))
	private void fletcher$sonarOnBlock(BlockHitResult hit, CallbackInfo ci) {
		if (!this.fletcher$sonar) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel level)) {
			return;
		}
		fletcher$ping(level, hit.getLocation(), null);
	}

	@Unique
	private void fletcher$ping(ServerLevel level, Vec3 at, Entity direct) {
		// прямую цель красим без запроса: свежие сущности до онбординга секций не видны
		if (direct instanceof LivingEntity living) {
			living.addEffect(new MobEffectInstance(MobEffects.GLOWING, 100, 0));
		}
		// шар радиусом 8, без стрелка и без зрителей; куб 17³ задевал бы углы на 13.9 блоков
		Entity owner = ((AbstractArrow) (Object) this).getOwner();
		AABB area = new AABB(at, at).inflate(8.0);
		for (LivingEntity mob : level.getEntitiesOfClass(LivingEntity.class, area,
			e -> e != owner && e.position().distanceToSqr(at) <= 64.0)) {
			mob.addEffect(new MobEffectInstance(MobEffects.GLOWING, 100, 0));
		}
	}

	/** Снежок: потушить огонь в 3×3 вокруг блока и снять горение с цели. */
	@Inject(method = "onHitEntity", at = @At("RETURN"))
	private void fletcher$snowOnEntity(EntityHitResult hit, CallbackInfo ci) {
		if (!this.fletcher$snow) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel)) {
			return;
		}
		hit.getEntity().clearFire();
	}

	@Inject(method = "onHitBlock", at = @At("RETURN"))
	private void fletcher$snowOnBlock(BlockHitResult hit, CallbackInfo ci) {
		if (!this.fletcher$snow) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel level)) {
			return;
		}
		BlockPos center = hit.getBlockPos();
		for (BlockPos pos : BlockPos.betweenClosed(center.offset(-1, -1, -1), center.offset(1, 1, 1))) {
			if (level.getBlockState(pos).getBlock() instanceof BaseFireBlock) {
				level.removeBlock(pos.immutable(), false);
			}
		}
	}

	@Inject(method = "onHitEntity", at = @At("HEAD"))
	private void fletcher$rememberDirection(EntityHitResult hit, CallbackInfo ci) {
		Vec3 motion = ((AbstractArrow) (Object) this).getDeltaMovement().multiply(1.0, 0.0, 1.0);
		double length = motion.length();
		this.fletcher$dirX = length < 1.0E-7 ? 0.0 : motion.x / length;
		this.fletcher$dirZ = length < 1.0E-7 ? 0.0 : motion.z / length;
	}

	/**
	 * Эффекты частей на попадании — только после успешного урона: ваниль зовёт {@code doPostHurtEffects}
	 * из ветки, где {@code hurt} вернул {@code true}. На отказе (кадры неуязвимости, креатив, отмена
	 * другим модом) эффектов нет — иначе вторая стрела мультивыстрела жгла бы цель без урона.
	 * <p>
	 * Горение растягиваем после ванильного поджога (оно ставит ровно 5 секунд), отбрасывание считаем
	 * по той же формуле, что ванильный «Удар», подсветка — обычный зельевой эффект, клиент рисует
	 * контур сам.
	 */
	@Inject(method = "doPostHurtEffects", at = @At("RETURN"))
	private void fletcher$postHurt(LivingEntity target, CallbackInfo ci) {
		AbstractArrow self = (AbstractArrow) (Object) this;
		// эндермена ваниль не поджигает — не меняем это правило
		if (this.fletcher$ignite > 0.0F && self.isOnFire() && !target.is(EntityTypes.ENDERMAN)) {
			target.igniteForSeconds(this.fletcher$ignite);
		}
		if (this.fletcher$glow > 0) {
			target.addEffect(new MobEffectInstance(MobEffects.GLOWING, this.fletcher$glow, 0));
		}
		// смола: Slowness II; длительность зажата при чтении, обычные зельевые стрелы поверх не мешают
		if (this.fletcher$slow > 0) {
			target.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, this.fletcher$slow, 1));
		}
		// ваниль при нулевом горизонтальном направлении не толкает вовсе — не добавляем «подскок»
		if (this.fletcher$knockback > 0.0F && (this.fletcher$dirX != 0.0 || this.fletcher$dirZ != 0.0)) {
			double resistance = Math.max(0.0, 1.0 - target.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE));
			double force = this.fletcher$knockback * 0.6 * resistance;
			if (force > 0.0) {
				target.push(this.fletcher$dirX * force, 0.1, this.fletcher$dirZ * force);
			}
		}
	}

	/** Кремень: стрела поджигает блок, в который воткнулась — как огниво, без своего предмета. */
	@Inject(method = "onHitBlock", at = @At("RETURN"))
	private void fletcher$onHitBlock(BlockHitResult hit, CallbackInfo ci) {
		// снежок главнее кремня: иначе порядок RETURN-инъекций решал бы, останется огонь или нет
		if (!this.fletcher$fire || this.fletcher$snow) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel level)) {
			return;
		}
		// огниво — действие игрока: без владельца (раздатчик) и там, где игроку нельзя взаимодействовать
		// (спавн-защита, чужой регион, приключение), огня не будет — та же проверка, что у ванильного
		// использования предмета на блоке
		if (!(self.getOwner() instanceof ServerPlayer owner)
			|| !owner.mayUseItemAt(hit.getBlockPos(), hit.getDirection(), self.getPickupItemStackOrigin())) {
			return;
		}
		BlockPos pos = hit.getBlockPos().relative(hit.getDirection());
		Direction direction = hit.getDirection();
		if (!BaseFireBlock.canBePlacedAt(level, pos, direction)) {
			return;
		}
		BlockState fire = BaseFireBlock.getState(level, pos);
		level.setBlock(pos, fire, 11);
		level.playSound(null, pos, SoundEvents.FLINTANDSTEEL_USE, SoundSource.BLOCKS, 1.0F,
			level.getRandom().nextFloat() * 0.4F + 0.8F);
	}

	/**
	 * Железный слиток: стрела ломает блок, в который воткнулась, без инструмента, но только до
	 * прочности 10 — камень, руды, алмазный блок, тяжёлое ядро. Твёрже (обсидиан, незерит, древние
	 * обломки, якорь возрождения, усилённый глубинный сланец) и неломаемое (отрицательная прочность:
	 * бедрок, барьер, командный и структурный блок) не берёт. Плата — сама стрела: после попадания
	 * она уничтожается, подобрать её нельзя.
	 * <p>
	 * Без игрока-владельца (скелет, раздатчик) и там, где игроку нельзя ломать (приключение,
	 * спавн-защита, граница мира), блок остаётся целым — стрела тогда просто втыкается, как обычная,
	 * и остаётся подбираемой: платить за несостоявшийся взлом нечем.
	 * <p>
	 * Ломание проходит через {@code PlayerBlockBreakEvents.BEFORE/AFTER} — иначе мод защиты территорий,
	 * который отменяет ломание игроком, стрелу не увидит. Улей дополнительно выпускает пчёл: ваниль
	 * делает это в {@code Block#playerDestroy}, а {@code Level#destroyBlock} его не зовёт.
	 */
	@Inject(method = "onHitBlock", at = @At("RETURN"))
	private void fletcher$breakBlock(BlockHitResult hit, CallbackInfo ci) {
		if (!this.fletcher$breaks) {
			return;
		}
		AbstractArrow self = (AbstractArrow) (Object) this;
		if (!(self.level() instanceof ServerLevel level)
			|| !(self.getOwner() instanceof ServerPlayer owner)) {
			return;
		}
		// те же проверки, что у ванильного разбивания игроком: приключение, спавн-защита, граница мира.
		// До чтения блока — за границей позиция может быть вне мира, там состояния блока просто нет.
		BlockPos pos = hit.getBlockPos();
		if (!level.mayInteract(owner, pos) || owner.blockActionRestricted(level, pos, owner.gameMode())) {
			return;
		}
		// destroyBlock прочность не проверяет вообще, поэтому потолок ставим сами: неломаемое
		// (отрицательная скорость) и всё твёрже 10 стрела не берёт — обсидиан, незерит, древние
		// обломки, якорь возрождения, усилённый глубинный сланец. Тег отдельно: модовый блок может
		// требовать алмазную кирку и при низкой прочности.
		BlockState state = level.getBlockState(pos);
		float hardness = state.getDestroySpeed(level, pos);
		if (hardness < 0.0F || hardness > 10.0F || state.is(BlockTags.NEEDS_DIAMOND_TOOL)) {
			return;
		}
		// моды защиты слушают этот же ивент, которым ваниль оборачивает ломание игроком
		BlockEntity blockEntity = level.getBlockEntity(pos);
		if (!PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(level, owner, pos, state, blockEntity)) {
			PlayerBlockBreakEvents.CANCELED.invoker().onBlockBreakCanceled(level, owner, pos, state, blockEntity);
			return;
		}
		// playerWillDestroy сюда не зовётся, а именно в нём ваниль злит пиглинов на сундук/золото
		// бастиона. Сначала ванильный вызов — он честно обрабатывает UNIVERSAL_ANGER вокруг игрока,
		// затем то же самое вокруг блока: стрела летит издалека, и пиглины у сундука иначе не узнают,
		// кто его сломал. Второй цикл повторяет тело PiglinAi.setAngerTarget (ANGRY_AT + UNIVERSAL_ANGER).
		if (state.is(BlockTags.GUARDED_BY_PIGLINS)) {
			PiglinAi.angerNearbyPiglins(level, owner, false);
			// самопроверка этот путь не покрывает: свежеспавненный пиглин до онбординга секций
			// не виден getEntitiesOfClass (та же причина, что у дропа); в игре чанк уже тикает
			for (Piglin piglin : level.getEntitiesOfClass(Piglin.class, new AABB(pos).inflate(16.0D))) {
				if (piglin.getBrain().isActive(Activity.IDLE)
					&& !owner.isInvisible() && piglin.canAttack(owner)) {
					piglin.getBrain().eraseMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
					piglin.getBrain().setMemoryWithExpiry(MemoryModuleType.ANGRY_AT, owner.getUUID(), 600L);
					if (level.getGameRules().get(GameRules.UNIVERSAL_ANGER)) {
						piglin.getBrain().setMemoryWithExpiry(MemoryModuleType.UNIVERSAL_ANGER, true, 600L);
					}
				}
			}
		}
		// пчёлы: Block#playerDestroy выпускает их, злит соседних пчёл и обновляет соседей, но
		// destroyBlock этого не делает — повторяем ванильную последовательность
		if (level.destroyBlock(pos, true, self, 512)) {
			if (blockEntity instanceof BeehiveBlockEntity hive) {
				ItemStack tool = self.getPickupItemStackOrigin();
				if (!EnchantmentHelper.hasTag(tool, EnchantmentTags.PREVENTS_BEE_SPAWNS_WHEN_MINING)) {
					hive.emptyAllLivingFromHive(owner, state, BeehiveBlockEntity.BeeReleaseStatus.EMERGENCY);
					Containers.updateNeighboursAfterDestroy(state, level, pos);
					fletcher$angerNearbyBees(level, pos);
				}
				CriteriaTriggers.BEE_NEST_DESTROYED.trigger(owner, state, tool, hive.getOccupantCount());
			}
			PlayerBlockBreakEvents.AFTER.invoker().afterBlockBreak(level, owner, pos, state, blockEntity);
			self.discard();
		}
	}

	/** Копия ванильного {@code BeehiveBlock#angerNearbyBees}: разорённый стрелой улей злит пчёл. */
	@Unique
	private static void fletcher$angerNearbyBees(ServerLevel level, BlockPos pos) {
		AABB area = new AABB(pos).inflate(8.0, 6.0, 8.0);
		List<Bee> bees = level.getEntitiesOfClass(Bee.class, area);
		if (bees.isEmpty()) {
			return;
		}
		List<Player> players = level.getEntitiesOfClass(Player.class, area);
		if (players.isEmpty()) {
			return;
		}
		for (Bee bee : bees) {
			if (bee.getTarget() == null) {
				bee.setTarget(Util.getRandom(players, level.getRandom()));
			}
		}
	}

	@Unique
	private void fletcher$applySpec() {
		AbstractArrow self = (AbstractArrow) (Object) this;
		ItemStack arrow = self.getPickupItemStackOrigin();
		if (!FletcherArrows.isFletcher(arrow)) {
			this.fletcher$drag = 0.0F;
			this.fletcher$gravity = 0.0;
			this.fletcher$ignite = 0.0F;
			this.fletcher$glow = 0;
			this.fletcher$fire = false;
			this.fletcher$breaks = false;
			this.fletcher$explode = false;
			this.fletcher$explodeFire = false;
			this.fletcher$knockback = 0.0F;
			this.fletcher$slow = 0;
			this.fletcher$aqua = false;
			this.fletcher$wind = false;
			this.fletcher$bounce = 0;
			this.fletcher$sonar = false;
			this.fletcher$snow = false;
			this.fletcher$damageScaled = false;
			// стек переписали на обычную стрелу (креатив, /data, чужой мод): возвращаем ванильную базу,
			// иначе наш урон остался бы навсегда — но только если мы его сами и ставили, иначе
			// затрём масштабирование от «Силы» лука
			if (this.fletcher$applied) {
				this.fletcher$applied = false;
				self.setBaseDamage(FletcherArrows.BASE_DAMAGE);
			}
			return;
		}
		this.fletcher$applied = true;
		this.fletcher$drag = FletcherArrows.dragOf(arrow);
		this.fletcher$gravity = FletcherArrows.gravityOf(arrow);
		this.fletcher$ignite = FletcherArrows.igniteOf(arrow);
		this.fletcher$glow = FletcherArrows.glowOf(arrow);
		this.fletcher$fire = FletcherArrows.setsFire(arrow);
		this.fletcher$breaks = FletcherArrows.breaksBlocks(arrow);
		this.fletcher$explode = FletcherArrows.explodes(arrow);
		this.fletcher$explodeFire = FletcherArrows.explodesFire(arrow);
		this.fletcher$knockback = FletcherArrows.knockbackOf(arrow);
		this.fletcher$slow = FletcherArrows.slowOf(arrow);
		this.fletcher$aqua = FletcherArrows.aquaOf(arrow);
		this.fletcher$wind = FletcherArrows.windOf(arrow);
		this.fletcher$bounce = FletcherArrows.bouncesOf(arrow);
		this.fletcher$sonar = FletcherArrows.sonarOf(arrow);
		this.fletcher$snow = FletcherArrows.snowOf(arrow);
		self.setBaseDamage(FletcherArrows.baseDamageOf(arrow));
		// огненное древко: стрела должна гореть сама, иначе ваниль не подожжёт цель.
		// 600 тиков — больше, чем летит стрела; вода и дождь тушат её штатно (clearFire в тике)
		if (this.fletcher$ignite > 0.0F && !self.isOnFire()) {
			self.setRemainingFireTicks(600);
		}
		// не ослабляем зачарование: у арбалета с «Пробиванием» уровень уже выставлен конструктором.
		// У взрывной и ветряной стрелы наоборот — обнуляем: они исчезают на первом контакте.
		int pierce = Math.max(self.getPierceLevel(), FletcherArrows.pierceOf(arrow));
		if (this.fletcher$explode || this.fletcher$wind) {
			pierce = 0;
		}
		if (pierce > 0 || this.fletcher$explode || this.fletcher$wind) {
			((AbstractArrowInvoker) self).fletcher$setPierceLevel((byte) pierce);
		}
	}
}
