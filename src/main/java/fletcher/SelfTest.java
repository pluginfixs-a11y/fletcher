package fletcher;

import fletcher.mixin.AbstractArrowInvoker;
import fletcher.mixin.WindChargeInvoker;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.AbstractWindCharge;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.BundleItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.core.Direction;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Самопроверка запускается только с {@code -Dfletcher.selftest} на тестовом сервере.
 * <p>
 * Игра в одиночку здесь не проверяется (нужен живой игрок), но проверяется главное: что миксин
 * реально применился к загруженному классу {@code AbstractArrow} (а не «собрался и молчит»),
 * что рецепт не зависит от порядка слотов и что все известные пути дюпа закрыты.
 * <p>
 * Тесты кликов идут через {@code menu.clicked(...)} — это ровно та точка, куда попадает пакет
 * клиента ({@code ServerGamePacketListenerImpl#handleContainerClick}), поэтому проверяются
 * настоящие ванильные ветки {@code doClick}, а не наши представления о них.
 */
public final class SelfTest {
	private static final Logger LOGGER = FletcherMod.LOGGER;

	private SelfTest() {
	}

	public static void run(MinecraftServer server) {
		boolean ok = true;
		try {
			ok &= containerTest();
			ok &= menuTest(server);
			ok &= clickPathsTest(server);
			ok &= arrowTest(server);
			ok &= clampTest(server);
			ok &= specialTest(server);
			ok &= quiverTest(server);
		} catch (Throwable t) {
			LOGGER.error("Fletcher: самопроверка упала", t);
			ok = false;
		}
		LOGGER.info("Fletcher: самопроверка — {}", ok ? "OK" : "ПРОВАЛ");
		if (!ok) {
			throw new IllegalStateException("Fletcher: самопроверка не прошла");
		}
		// тестовый прогон не должен висеть: гасим сервер сразу после отчёта
		Thread stopper = new Thread(() -> server.halt(false), "fletcher-selftest-stop");
		stopper.setDaemon(true);
		stopper.start();
	}

	private static FakePlayer freshPlayer(MinecraftServer server) {
		FakePlayer player = FakePlayer.get(server.overworld());
		player.getInventory().clearContent();
		return player;
	}

	private static boolean containerTest() {
		// порядок жёсткий: 0 — оперение, 1 — древко, 2 — наконечник
		FletcherInventory inventory = new FletcherInventory();
		inventory.setItem(0, new ItemStack(Items.FEATHER, 3));
		inventory.setItem(1, new ItemStack(Items.STICK, 3));
		inventory.setItem(2, new ItemStack(Items.IRON_NUGGET, 3));

		ItemStack output = inventory.getItem(FletcherInventory.SLOT_OUTPUT);
		boolean built = !output.isEmpty() && output.getCount() == FletcherArrows.ARROWS_PER_CRAFT;
		inventory.consumeInputs();
		boolean consumed = inventory.getItem(0).getCount() == 2
			&& inventory.getItem(1).getCount() == 2
			&& inventory.getItem(2).getCount() == 2
			&& !inventory.getItem(FletcherInventory.SLOT_OUTPUT).isEmpty();

		// обратный порядок — не рецепт
		FletcherInventory wrong = new FletcherInventory();
		wrong.setItem(0, new ItemStack(Items.STICK));
		wrong.setItem(1, new ItemStack(Items.FEATHER));
		wrong.setItem(2, new ItemStack(Items.IRON_NUGGET));
		boolean wrongOrder = wrong.getItem(FletcherInventory.SLOT_OUTPUT).isEmpty();

		// дубль роли и мусор тоже не дают результата
		FletcherInventory junk = new FletcherInventory();
		junk.setItem(0, new ItemStack(Items.FEATHER));
		junk.setItem(1, new ItemStack(Items.FEATHER));
		junk.setItem(2, new ItemStack(Items.FLINT));
		boolean junkIgnored = junk.getItem(FletcherInventory.SLOT_OUTPUT).isEmpty();

		// добавка опциональна: порох делает результат взрывным, горящее древко — ещё и огненным
		FletcherInventory withAddon = new FletcherInventory();
		withAddon.setItem(0, new ItemStack(Items.FEATHER, 3));
		withAddon.setItem(1, new ItemStack(Items.STICK, 3));
		withAddon.setItem(2, new ItemStack(Items.IRON_NUGGET, 3));
		withAddon.setItem(FletcherInventory.SLOT_ADDON, new ItemStack(Items.GUNPOWDER, 3));
		ItemStack explosive = withAddon.getItem(FletcherInventory.SLOT_OUTPUT);
		boolean addonBuilt = FletcherArrows.explodes(explosive)
			&& !FletcherArrows.explodesFire(explosive)
			&& FletcherArrows.pierceOf(explosive) == 0;
		withAddon.consumeInputs();
		boolean addonConsumed = withAddon.getItem(0).getCount() == 2
			&& withAddon.getItem(1).getCount() == 2
			&& withAddon.getItem(2).getCount() == 2
			&& withAddon.getItem(FletcherInventory.SLOT_ADDON).getCount() == 2
			&& FletcherArrows.explodes(withAddon.getItem(FletcherInventory.SLOT_OUTPUT));

		FletcherInventory fireInv = new FletcherInventory();
		fireInv.setItem(0, new ItemStack(Items.FEATHER));
		fireInv.setItem(1, new ItemStack(Items.BLAZE_ROD));
		fireInv.setItem(2, new ItemStack(Items.IRON_NUGGET));
		fireInv.setItem(FletcherInventory.SLOT_ADDON, new ItemStack(Items.GUNPOWDER));
		ItemStack fiery = fireInv.getItem(FletcherInventory.SLOT_OUTPUT);
		boolean fieryBuilt = FletcherArrows.explodes(fiery) && FletcherArrows.explodesFire(fiery);

		// слот не принимает чужую роль, слот 3 — только добавки
		boolean filter = inventory.canPlaceItem(0, new ItemStack(Items.FEATHER))
			&& !inventory.canPlaceItem(0, new ItemStack(Items.STICK))
			&& !inventory.canPlaceItem(1, new ItemStack(Items.IRON_NUGGET))
			&& !inventory.canPlaceItem(2, new ItemStack(Items.FEATHER))
			&& inventory.canPlaceItem(FletcherInventory.SLOT_ADDON, new ItemStack(Items.GUNPOWDER))
			&& !inventory.canPlaceItem(FletcherInventory.SLOT_ADDON, new ItemStack(Items.STRING))
			&& !inventory.canPlaceItem(FletcherInventory.SLOT_ADDON, new ItemStack(Items.FEATHER))
			&& !inventory.canPlaceItem(1, new ItemStack(Items.GUNPOWDER));
		// результат (4) не принимает ничего: без отдельной ветки roleForSlot(4) == roleOf(мусор) давало true
		boolean outputSealed = !inventory.canPlaceItem(FletcherInventory.SLOT_OUTPUT, new ItemStack(Items.DIRT))
			&& !inventory.canPlaceItem(FletcherInventory.SLOT_OUTPUT, new ItemStack(Items.FEATHER))
			&& !inventory.canPlaceItem(FletcherInventory.SLOT_OUTPUT, ItemStack.EMPTY);

		LOGGER.info("Fletcher: контейнер — результат {}, расход {}, порядок {}, мусор {}, роли {}, "
				+ "добавка {}, расход добавки {}, огненный взрыв {}, результат запечатан {}",
			ok(built), ok(consumed), ok(wrongOrder), ok(junkIgnored), ok(filter),
			ok(addonBuilt), ok(addonConsumed), ok(fieryBuilt), ok(outputSealed));
		return built && consumed && wrongOrder && junkIgnored && filter
			&& addonBuilt && addonConsumed && fieryBuilt && outputSealed;
	}

	private static boolean menuTest(MinecraftServer server) {
		FakePlayer player = freshPlayer(server);
		FletcherInventory inventory = new FletcherInventory();
		FletcherMenu menu = new FletcherMenu(0, player.getInventory(), inventory, BlockPos.ZERO);

		boolean slots = menu.slots.size() == 41;

		// подсказки по ролям: слот 0 — оперение, 1 — древко, 2 — наконечник, 3 — добавка
		boolean preview = !menu.slots.get(0).getItem().isEmpty()
			&& FletcherArrows.roleOf(menu.slots.get(0).getItem()) == FletcherArrows.Role.FEATHER
			&& FletcherArrows.roleOf(menu.slots.get(1).getItem()) == FletcherArrows.Role.SHAFT
			&& FletcherArrows.roleOf(menu.slots.get(2).getItem()) == FletcherArrows.Role.HEAD
			&& FletcherArrows.isAddon(menu.slots.get(3).getItem())
			&& inventory.getItem(0).isEmpty() && inventory.getItem(3).isEmpty();

		// подсказка прячется, когда в руке предмет
		menu.setCarried(new ItemStack(Items.FEATHER, 2));
		boolean previewHidden = menu.slots.get(0).getItem().isEmpty()
			&& menu.slots.get(3).getItem().isEmpty() && inventory.getItem(0).isEmpty();

		// чужую роль слот не принимает: перо не ложится в слот древка, порох — в слот древка,
		// а перо — в слот добавки
		menu.setCarried(new ItemStack(Items.FEATHER, 1));
		menu.clicked(1, 0, ContainerInput.PICKUP, player);
		boolean wrongRole = inventory.getItem(1).isEmpty() && menu.getCarried().getCount() == 1;
		menu.setCarried(new ItemStack(Items.GUNPOWDER, 1));
		menu.clicked(1, 0, ContainerInput.PICKUP, player);
		wrongRole &= inventory.getItem(1).isEmpty() && menu.getCarried().getCount() == 1;
		menu.setCarried(new ItemStack(Items.FEATHER, 1));
		menu.clicked(3, 0, ContainerInput.PICKUP, player);
		wrongRole &= inventory.getItem(3).isEmpty() && menu.getCarried().getCount() == 1;
		menu.setCarried(ItemStack.EMPTY);

		// левая кладка: ваниль сама зовёт safeInsert и пишет в контейнер, подсказку не трогает
		menu.setCarried(new ItemStack(Items.FEATHER, 2));
		menu.clicked(0, 0, ContainerInput.PICKUP, player);
		boolean placed = inventory.getItem(0).getCount() == 2
			&& menu.getCarried().isEmpty()
			&& inventory.getPreview(0).isEmpty();

		// правая кладка: один предмет, остаток остаётся в руке и доливается левой
		menu.setCarried(new ItemStack(Items.STICK, 2));
		menu.clicked(1, 1, ContainerInput.PICKUP, player);
		boolean placedOne = inventory.getItem(1).getCount() == 1 && menu.getCarried().getCount() == 1;
		menu.clicked(1, 0, ContainerInput.PICKUP, player);
		boolean merged = inventory.getItem(1).getCount() == 2 && menu.getCarried().isEmpty();

		// shift-click из инвентаря сам находит свободный слот материала (меню 6 = инвентарь 10)
		player.getInventory().setItem(10, new ItemStack(Items.IRON_NUGGET, 2));
		menu.quickMoveStack(player, 6);
		boolean autoPlaced = player.getInventory().getItem(10).isEmpty()
			&& inventory.getItem(2).getCount() == 2;

		// shift-click добавки: порох сам находит слот 3, результат становится взрывным
		player.getInventory().setItem(11, new ItemStack(Items.GUNPOWDER, 2));
		menu.quickMoveStack(player, 7);
		boolean addonAutoPlaced = player.getInventory().getItem(11).isEmpty()
			&& inventory.getItem(FletcherInventory.SLOT_ADDON).getCount() == 2;
		boolean explosiveOutput = FletcherArrows.explodes(inventory.getItem(FletcherInventory.SLOT_OUTPUT));

		// комплект собран, но в руке палка — выдача не должна пройти
		menu.setCarried(new ItemStack(Items.STICK, 2));
		menu.clicked(FletcherInventory.SLOT_OUTPUT, 0, ContainerInput.PICKUP, player);
		boolean busyHand = menu.getCarried().getCount() == 2 && !inventory.getItem(0).isEmpty();

		// пустая рука: 4 стрелы на курсор, списан один комплект
		menu.setCarried(ItemStack.EMPTY);
		menu.clicked(FletcherInventory.SLOT_OUTPUT, 0, ContainerInput.PICKUP, player);
		ItemStack carried = menu.getCarried();
		boolean took = !carried.isEmpty()
			&& carried.getItem() == Items.ARROW
			&& carried.getCount() == FletcherArrows.ARROWS_PER_CRAFT
			&& inventory.getItem(0).getCount() == 1
			&& inventory.getItem(1).getCount() == 1
			&& inventory.getItem(2).getCount() == 1
			&& inventory.getItem(FletcherInventory.SLOT_ADDON).getCount() == 1;

		// второй клик с занятой рукой: ни выдачи, ни расхода
		menu.clicked(FletcherInventory.SLOT_OUTPUT, 0, ContainerInput.PICKUP, player);
		boolean blocked = menu.getCarried().getCount() == FletcherArrows.ARROWS_PER_CRAFT
			&& inventory.getItem(0).getCount() == 1;

		// убрали добавку — результат снова обычная стрела
		inventory.setItem(FletcherInventory.SLOT_ADDON, ItemStack.EMPTY);
		boolean addonRemoved = !FletcherArrows.explodes(inventory.getItem(FletcherInventory.SLOT_OUTPUT));
		// и вернули одну, чтобы финальный shift-click проверил расход последней добавки
		inventory.setItem(FletcherInventory.SLOT_ADDON, new ItemStack(Items.GUNPOWDER));

		// зачарование не слабеет, а состав перечитывается: 4 уровня пробивания уцелевают после смены
		// предмета, но урон и инерция берутся из нового стека (иначе проверка была бы тавтологией)
		boolean pierceKept = false;
		Arrow probe = null;
		try {
			ItemStack first = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.IRON_NUGGET));
			ItemStack second = FletcherArrows.build(
				new ItemStack(Items.PAPER), new ItemStack(Items.BAMBOO), new ItemStack(Items.FLINT));
			probe = new Arrow(server.overworld(), 0.0D, 128.0D, 0.0D, first, new ItemStack(Items.BOW));
			((AbstractArrowInvoker) probe).fletcher$setPierceLevel((byte) 4);
			Method setPickup = AbstractArrow.class.getDeclaredMethod("setPickupItemStack", ItemStack.class);
			setPickup.setAccessible(true);
			setPickup.invoke(probe, second);
			pierceKept = probe.getPierceLevel() == 4
				&& Math.abs(drag(probe) - FletcherArrows.dragOf(second)) < 1.0E-6F
				&& Math.abs(damage(probe) - FletcherArrows.baseDamageOf(second)) < 1.0E-6D;
		} catch (ReflectiveOperationException e) {
			LOGGER.error("Fletcher: проверка пробивания упала", e);
		} finally {
			if (probe != null) {
				probe.discard();
			}
		}

		// в слот результата положить нельзя
		boolean outputLocked = !menu.slots.get(FletcherInventory.SLOT_OUTPUT).mayPlace(new ItemStack(Items.ARROW));

		// shift-click забирает остаток и гасит результат; освободившиеся слоты снова с подсказкой
		menu.setCarried(ItemStack.EMPTY);
		menu.clicked(FletcherInventory.SLOT_OUTPUT, 0, ContainerInput.QUICK_MOVE, player);
		boolean drained = inventory.getItem(0).isEmpty()
			&& inventory.getItem(1).isEmpty()
			&& inventory.getItem(2).isEmpty()
			&& inventory.getItem(FletcherInventory.SLOT_ADDON).isEmpty()
			&& inventory.getItem(FletcherInventory.SLOT_OUTPUT).isEmpty()
			&& !menu.slots.get(0).getItem().isEmpty()
			&& FletcherArrows.isAddon(menu.slots.get(3).getItem());
		// подсказку добавки нельзя забрать, как и остальные подсказки
		boolean addonPreviewLocked = !menu.slots.get(3).mayPickup(player);
		menu.clicked(FletcherInventory.SLOT_OUTPUT, 0, ContainerInput.PICKUP, player);
		boolean noGhostOutput = menu.getCarried().isEmpty();

		boolean ok = slots && preview && previewHidden && wrongRole && placed && placedOne && merged && autoPlaced
			&& addonAutoPlaced && explosiveOutput && busyHand && took && blocked && addonRemoved && pierceKept
			&& outputLocked && addonPreviewLocked && drained && noGhostOutput;
		LOGGER.info("Fletcher: меню — слоты {}, подсказка {}, спрятана {}, чужая роль {}, кладка {}, правая {}, долив {}, "
				+ "автораскладка {}, добавка {}, взрывной результат {}, занятая рука {}, выдача {}, блок {}, "
				+ "добавка убрана {}, пробивание-не-слабеет {}, блокировка {}, подсказка добавки {}, расход {}, без пустышки {}",
			ok(slots), ok(preview), ok(previewHidden), ok(wrongRole), ok(placed), ok(placedOne), ok(merged),
			ok(autoPlaced), ok(addonAutoPlaced), ok(explosiveOutput), ok(busyHand), ok(took), ok(blocked),
			ok(addonRemoved), ok(pierceKept), ok(outputLocked), ok(addonPreviewLocked), ok(drained),
			ok(noGhostOutput));
		return ok;
	}

	/** Пути, которыми ваниль умеет дюпать или падать: драг, двойной клик, CLONE, THROW, отрицательный слот. */
	private static boolean clickPathsTest(MinecraftServer server) {
		FakePlayer player = freshPlayer(server);

		// F/хотбар в слот с подсказкой: кость — древко, ложится только в слот 1
		FletcherInventory swapInv = new FletcherInventory();
		FletcherMenu swapMenu = new FletcherMenu(0, player.getInventory(), swapInv, BlockPos.ZERO);
		player.getInventory().setItem(0, new ItemStack(Items.BONE, 5));
		swapMenu.clicked(1, 0, ContainerInput.SWAP, player);
		boolean swapped = swapInv.getItem(1).getCount() == 5 && player.getInventory().getItem(0).isEmpty();
		player.getInventory().setItem(0, new ItemStack(Items.BONE, 3));
		swapMenu.clicked(2, 0, ContainerInput.SWAP, player);
		boolean swapRejected = swapInv.getItem(2).isEmpty() && player.getInventory().getItem(0).getCount() == 3;

		// F в слот добавки: порох ложится, перо — нет
		player.getInventory().setItem(0, new ItemStack(Items.GUNPOWDER, 5));
		swapMenu.clicked(3, 0, ContainerInput.SWAP, player);
		boolean addonSwapped = swapInv.getItem(3).getCount() == 5
			&& player.getInventory().getItem(0).isEmpty();
		player.getInventory().setItem(0, new ItemStack(Items.FEATHER, 3));
		swapMenu.clicked(3, 0, ContainerInput.SWAP, player);
		boolean addonSwapRejected = swapInv.getItem(3).getCount() == 5
			&& player.getInventory().getItem(0).getCount() == 3;
		player.getInventory().setItem(0, ItemStack.EMPTY);

		// нитка добавкой больше не является: F в слот 3 и shift-click её не принимают
		FletcherInventory stringSwapInv = new FletcherInventory();
		FletcherMenu stringSwapMenu = new FletcherMenu(6, player.getInventory(), stringSwapInv, BlockPos.ZERO);
		player.getInventory().setItem(0, new ItemStack(Items.STRING, 3));
		stringSwapMenu.clicked(3, 0, ContainerInput.SWAP, player);
		boolean stringSwapRejected = stringSwapInv.getItem(3).isEmpty()
			&& player.getInventory().getItem(0).getCount() == 3;
		player.getInventory().setItem(0, ItemStack.EMPTY);
		player.getInventory().setItem(9, new ItemStack(Items.STRING, 2));
		stringSwapMenu.quickMoveStack(player, 5);
		boolean stringShiftRejected = stringSwapInv.getItem(3).isEmpty()
			&& player.getInventory().getItem(9).getCount() == 2;
		player.getInventory().setItem(9, ItemStack.EMPTY);

		// драг по двум слотам: перья принимает только слот 0, чужой слот их не берёт
		FletcherInventory dragInv = new FletcherInventory();
		FletcherMenu dragMenu = new FletcherMenu(1, player.getInventory(), dragInv, BlockPos.ZERO);
		dragMenu.setCarried(new ItemStack(Items.FEATHER, 5));
		dragMenu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ContainerInput.QUICK_CRAFT, player);
		dragMenu.clicked(0, AbstractContainerMenu.getQuickcraftMask(1, 0), ContainerInput.QUICK_CRAFT, player);
		dragMenu.clicked(1, AbstractContainerMenu.getQuickcraftMask(1, 0), ContainerInput.QUICK_CRAFT, player);
		dragMenu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(2, 0), ContainerInput.QUICK_CRAFT, player);
		boolean drag = dragInv.getItem(0).getCount() == 5
			&& dragInv.getItem(1).isEmpty()
			&& dragMenu.getCarried().isEmpty();

		// драг только по чужому слоту: ничего не происходит
		dragMenu.setCarried(new ItemStack(Items.FEATHER, 5));
		dragMenu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ContainerInput.QUICK_CRAFT, player);
		dragMenu.clicked(1, AbstractContainerMenu.getQuickcraftMask(1, 0), ContainerInput.QUICK_CRAFT, player);
		dragMenu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(2, 0), ContainerInput.QUICK_CRAFT, player);
		boolean dragRejected = dragInv.getItem(1).isEmpty() && dragMenu.getCarried().getCount() == 5;

		// драг добавки: порох ложится только в слот 3, нитка добавкой больше не является
		FletcherInventory addonDragInv = new FletcherInventory();
		FletcherMenu addonDragMenu = new FletcherMenu(3, player.getInventory(), addonDragInv, BlockPos.ZERO);
		addonDragMenu.setCarried(new ItemStack(Items.GUNPOWDER, 4));
		addonDragMenu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ContainerInput.QUICK_CRAFT, player);
		addonDragMenu.clicked(3, AbstractContainerMenu.getQuickcraftMask(1, 0), ContainerInput.QUICK_CRAFT, player);
		addonDragMenu.clicked(1, AbstractContainerMenu.getQuickcraftMask(1, 0), ContainerInput.QUICK_CRAFT, player);
		addonDragMenu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(2, 0), ContainerInput.QUICK_CRAFT, player);
		boolean addonDrag = addonDragInv.getItem(3).getCount() == 4
			&& addonDragInv.getItem(1).isEmpty()
			&& addonDragMenu.getCarried().isEmpty();
		FletcherInventory stringInv = new FletcherInventory();
		FletcherMenu stringMenu = new FletcherMenu(4, player.getInventory(), stringInv, BlockPos.ZERO);
		stringMenu.setCarried(new ItemStack(Items.STRING, 4));
		stringMenu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ContainerInput.QUICK_CRAFT, player);
		stringMenu.clicked(3, AbstractContainerMenu.getQuickcraftMask(1, 0), ContainerInput.QUICK_CRAFT, player);
		stringMenu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(2, 0), ContainerInput.QUICK_CRAFT, player);
		boolean stringRejected = stringInv.getItem(3).isEmpty() && stringMenu.getCarried().getCount() == 4;

		// подсказка, двойной клик, CLONE, Q и отрицательный слот — на чистом столе
		FletcherInventory inventory = new FletcherInventory();
		FletcherMenu menu = new FletcherMenu(2, player.getInventory(), inventory, BlockPos.ZERO);
		inventory.setPreview(0, new ItemStack(Items.FEATHER));

		// двойной клик по инвентарю не должен утащить подсказку из стола
		menu.setCarried(new ItemStack(Items.FEATHER, 10));
		menu.clicked(40, 0, ContainerInput.PICKUP_ALL, player);
		boolean pickAll = menu.getCarried().getCount() == 10 && inventory.getItem(0).isEmpty();

		// creative CLONE по подсказке не должен выдать 64 предмета
		menu.setCarried(ItemStack.EMPTY);
		menu.clicked(0, 0, ContainerInput.CLONE, player);
		boolean clone = menu.getCarried().isEmpty() && inventory.getItem(0).isEmpty();

		// Q по слоту с подсказкой ничего не выбрасывает
		menu.clicked(0, 0, ContainerInput.THROW, player);
		boolean throwSafe = inventory.getItem(0).isEmpty() && inventory.getPreview(0).getCount() == 1;

		// CLONE и Q по подсказке добавки тоже ничего не выдают
		inventory.setPreview(3, new ItemStack(Items.GUNPOWDER));
		menu.setCarried(ItemStack.EMPTY);
		menu.clicked(3, 0, ContainerInput.CLONE, player);
		boolean addonClone = menu.getCarried().isEmpty() && inventory.getItem(3).isEmpty();
		menu.clicked(3, 0, ContainerInput.THROW, player);
		boolean addonThrowSafe = inventory.getItem(3).isEmpty() && inventory.getPreview(3).getCount() == 1;

		// отрицательный слот с SWAP раньше ронял сервер на slots.get(-1)
		boolean negativeSafe = true;
		try {
			menu.clicked(-999, 0, ContainerInput.SWAP, player);
			menu.clicked(-1, 0, ContainerInput.THROW, player);
		} catch (RuntimeException e) {
			negativeSafe = false;
			LOGGER.error("Fletcher: отрицательный слот не перехвачен", e);
		}

		boolean ok = swapped && swapRejected && addonSwapped && addonSwapRejected
			&& stringSwapRejected && stringShiftRejected && drag && dragRejected
			&& addonDrag && stringRejected && pickAll && clone && throwSafe && addonClone && addonThrowSafe
			&& negativeSafe;
		LOGGER.info("Fletcher: клики — F {}, F-чужая {}, F-добавка {}, F-добавка-чужая {}, F-нитка {}, "
				+ "shift-нитка {}, драг {}, драг-чужая {}, драг-добавка {}, драг-нитка {}, двойной {}, "
				+ "CLONE {}, Q {}, CLONE-добавка {}, Q-добавка {}, отрицательный слот {}",
			ok(swapped), ok(swapRejected), ok(addonSwapped), ok(addonSwapRejected),
			ok(stringSwapRejected), ok(stringShiftRejected), ok(drag), ok(dragRejected),
			ok(addonDrag), ok(stringRejected), ok(pickAll), ok(clone), ok(throwSafe), ok(addonClone),
			ok(addonThrowSafe), ok(negativeSafe));
		return ok;
	}

	private static boolean arrowTest(MinecraftServer server) throws Exception {
		ServerLevel level = server.overworld();
		ItemStack stack = FletcherArrows.build(
			new ItemStack(Items.FEATHER),
			new ItemStack(Items.STICK),
			new ItemStack(Items.IRON_NUGGET)
		);
		if (stack.isEmpty()) {
			LOGGER.error("Fletcher: стрела не собралась");
			return false;
		}

		Arrow arrow = new Arrow(level, 0.0D, 128.0D, 0.0D, stack, new ItemStack(Items.BOW));
		float drag = drag(arrow);
		double damage = damage(arrow);
		int pierce = arrow.getPierceLevel();
		boolean ok = Math.abs(drag - FletcherArrows.dragOf(stack)) < 1.0E-6F
			&& Math.abs(damage - FletcherArrows.baseDamageOf(stack)) < 1.0E-6D
			&& pierce == FletcherArrows.pierceOf(stack);
		LOGGER.info("Fletcher: стрела drag={} (ожид. {}), damage={} (ожид. {}), pierce={} (ожид. {})",
			drag, FletcherArrows.dragOf(stack), damage, FletcherArrows.baseDamageOf(stack),
			pierce, FletcherArrows.pierceOf(stack));
		arrow.discard();

		// добавки: порох — взрыв без пробивания; горящее древко делает взрыв огненным
		ItemStack explosive = FletcherArrows.build(
			new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.IRON_NUGGET),
			new ItemStack(Items.GUNPOWDER));
		ItemStack fiery = FletcherArrows.build(
			new ItemStack(Items.FEATHER), new ItemStack(Items.BLAZE_ROD), new ItemStack(Items.IRON_NUGGET),
			new ItemStack(Items.GUNPOWDER));
		boolean addonKeys = FletcherArrows.explodes(explosive) && !FletcherArrows.explodesFire(explosive)
			&& FletcherArrows.pierceOf(explosive) == 0
			&& FletcherArrows.explodes(fiery) && FletcherArrows.explodesFire(fiery);
		ItemLore explosiveLore = explosive.get(DataComponents.LORE);
		ItemLore fieryLore = fiery.get(DataComponents.LORE);
		boolean addonLore = explosiveLore != null && explosiveLore.lines().size() == 3
			&& ("Взрыв: " + FletcherArrows.EXPLOSION_POWER)
				.equals(explosiveLore.lines().getFirst().getString())
			&& fieryLore != null && fieryLore.lines().size() == 3
			&& ("Взрыв: " + FletcherArrows.EXPLOSION_POWER + " (огонь)")
				.equals(fieryLore.lines().getFirst().getString())
			&& explosive.get(DataComponents.CUSTOM_NAME).getString().endsWith("· порох");
		LOGGER.info("Fletcher: добавки — ключи {}, лор {} (порох {} строк, огненный {} строк)",
			ok(addonKeys), ok(addonLore), explosiveLore == null ? "?" : explosiveLore.lines().size(),
			fieryLore == null ? "?" : fieryLore.lines().size());

		// стек переписали на обычную стрелу: наша база обязана сняться (иначе 3.0 висит навсегда),
		// а ванильный урон от «Силы» лука — остаться, поэтому сброс только если мы сами его ставили
		boolean reset = false;
		Arrow plain = null;
		try {
			plain = new Arrow(level, 0.0D, 128.0D, 0.0D, stack, new ItemStack(Items.BOW));
			Method setPickup = AbstractArrow.class.getDeclaredMethod("setPickupItemStack", ItemStack.class);
			setPickup.setAccessible(true);
			setPickup.invoke(plain, new ItemStack(Items.ARROW));
			reset = Math.abs(damage(plain) - FletcherArrows.BASE_DAMAGE) < 1.0E-6D
				&& Math.abs(drag(plain) - FletcherArrows.BASE_DRAG) < 1.0E-6F;
		} catch (ReflectiveOperationException e) {
			LOGGER.error("Fletcher: проверка сброса состава упала", e);
		} finally {
			if (plain != null) {
				plain.discard();
			}
		}
		LOGGER.info("Fletcher: сброс на обычную стрелу — drag={}, damage={} (ожид. ванильные {} / {})",
			reset ? "0.99" : "?", reset ? "2.0" : "?", FletcherArrows.BASE_DRAG, FletcherArrows.BASE_DAMAGE);
		return ok && reset && addonKeys && addonLore;
	}

	/** NBT можно подделать командой или креативом: значения обязаны зажиматься. */
	private static boolean clampTest(MinecraftServer server) throws Exception {
		ServerLevel level = server.overworld();
		ItemStack forged = forgedArrow(5.0F, 1000.0F, 99);
		Arrow arrow = new Arrow(level, 0.0D, 128.0D, 0.0D, forged, new ItemStack(Items.BOW));
		boolean clamped = Math.abs(drag(arrow) - 0.997F) < 1.0E-6F
			&& Math.abs(damage(arrow) - 6.5D) < 1.0E-6D
			&& arrow.getPierceLevel() == 3;
		arrow.discard();
		LOGGER.info("Fletcher: подделка — drag={}, damage={}, pierce={} (ожид. 0.997 / 6.5 / 3)",
			drag(arrow), damage(arrow), arrow.getPierceLevel());

		// NaN/Infinity проскакивают через Mth.clamp: сравнивать с ними бессмысленно, а baseDamage=NaN
		// оставляет жертву с NaN-здоровьем. Такие значения обязаны падать к ванильным.
		Arrow nan = new Arrow(level, 0.0D, 128.0D, 0.0D,
			forgedArrow(Float.NaN, Float.NaN, 0), new ItemStack(Items.BOW));
		boolean nanSafe = Math.abs(drag(nan) - FletcherArrows.BASE_DRAG) < 1.0E-6F
			&& Math.abs(damage(nan) - FletcherArrows.BASE_DAMAGE) < 1.0E-6D;
		nan.discard();
		Arrow infinite = new Arrow(level, 0.0D, 128.0D, 0.0D,
			forgedArrow(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0), new ItemStack(Items.BOW));
		boolean infiniteSafe = Math.abs(drag(infinite) - FletcherArrows.BASE_DRAG) < 1.0E-6F
			&& Math.abs(damage(infinite) - FletcherArrows.BASE_DAMAGE) < 1.0E-6D;
		infinite.discard();
		LOGGER.info("Fletcher: NaN — drag={}, damage={}; Infinity — drag={}, damage={} (ожид. ванильные {}, {})",
			drag(nan), damage(nan), drag(infinite), damage(infinite),
			FletcherArrows.BASE_DRAG, FletcherArrows.BASE_DAMAGE);

		// потолок чтения обязан совпадать с самым сильным честным набором, иначе лор обещает одно,
		// а на выстреле получается другое. Сверяем сырое число из NBT: baseDamageOf уже обрезан,
		// и дрейф таблицы вверх (алмаз 2.5 -> 3.5) по нему не поймать.
		ItemStack best = FletcherArrows.build(
			new ItemStack(Items.LEATHER), new ItemStack(Items.BLAZE_ROD), new ItemStack(Items.DIAMOND));
		float rawDamage = storedDamage(best);
		float readDamage = FletcherArrows.baseDamageOf(best);
		boolean bestReadable = Math.abs(rawDamage - 6.5F) < 1.0E-6F
			&& Math.abs(readDamage - rawDamage) < 1.0E-6F;
		LOGGER.info("Fletcher: лучший набор — в NBT damage={}, на чтении={} (ожид. 6.5 / 6.5, без обрезки)",
			rawDamage, readDamage);

		// NaN ловит не только миксин (у него свой guard > 0): сама dragOf обязана вернуть 0,
		// иначе защиту можно снять и ничего не заметить
		boolean nanDrag = FletcherArrows.dragOf(forgedArrow(Float.NaN, FletcherArrows.BASE_DAMAGE, 0)) == 0.0F
			&& FletcherArrows.dragOf(
				forgedArrow(Float.POSITIVE_INFINITY, FletcherArrows.BASE_DAMAGE, 0)) == 0.0F
			&& FletcherArrows.dragOf(forgedArrow(-1.0F, FletcherArrows.BASE_DAMAGE, 0)) == 0.0F;
		LOGGER.info("Fletcher: dragOf на NaN / Infinity / -1 — все 0: {}", nanDrag);

		return clamped && nanSafe && infiniteSafe && bestReadable && nanDrag;
	}

	/** Сырое значение урона, записанное в {@code custom_data.fletcher} (без обрезки на чтении). */
	private static float storedDamage(ItemStack stack) {
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		return data == null ? 0.0F
			: data.copyTag().getCompoundOrEmpty(FletcherArrows.NBT_ROOT)
				.getFloatOr(FletcherArrows.KEY_DAMAGE, 0.0F);
	}

	/** Стрела с подделанным {@code custom_data.fletcher}. */
	private static ItemStack forgedArrow(float drag, float damage, int pierce) {
		ItemStack stack = new ItemStack(Items.ARROW, 4);
		CompoundTag tag = new CompoundTag();
		tag.putFloat(FletcherArrows.KEY_DRAG, drag);
		tag.putFloat(FletcherArrows.KEY_DAMAGE, damage);
		tag.putInt(FletcherArrows.KEY_PIERCE, pierce);
		CustomData.update(DataComponents.CUSTOM_DATA, stack, root -> root.put(FletcherArrows.NBT_ROOT, tag));
		return stack;
	}

	/**
	 * Особые свойства частей: гравитация мембраны, огонь блейза, подсветка аметиста, огонь по блоку
	 * от кремня и отбрасывание кости. Попадание зовётся настоящим {@code onHitEntity}, а не своей
	 * копией логики — иначе проверяли бы себя, а не игру.
	 * <p>
	 * Эффекты навешиваются в {@code doPostHurtEffects}, поэтому отдельно проверяется, что в кадры
	 * неуязвимости (второе попадание подряд) они не проходят: иначе мультивыстрел жёг бы цель без урона.
	 */
	private static boolean specialTest(MinecraftServer server) throws Exception {
		ServerLevel level = server.overworld();
		List<Entity> spawned = new ArrayList<>();
		BlockPos stone = new BlockPos(1000, 200, 1000);
		boolean stonePlaced = false;

		boolean glide;
		boolean lit;
		boolean ignites;
		boolean glows;
		double vanillaPush;
		double push;
		boolean firePlaced;
		boolean fireRespectsOwner;
		boolean ironHalves;
		boolean ironBreaks;
		boolean ironSpends;
		boolean ironSparesUnbreakable;
		boolean ironSparesDurable;
		boolean ironRespectsOwner;
		boolean ironRespectsBorder;
		boolean ironRespectsAdventure;
		boolean ironRespectsVeto;
		boolean beeNestBreaks;
		boolean windPushes;
		boolean ricochetBounces;
		boolean resinSlows;
		boolean aquaHitsWater;
		boolean sonarGlows;
		boolean snowExtinguishes;
		boolean closeRangeHalves;
		boolean ironFlight;
		boolean explodesBlock;
		boolean explodesEntity;
		boolean explodesFlight;
		boolean explodesFireWire;
		boolean noEffectInIFrames;
		boolean ownerlessBurns;
		boolean noDownPush;
		boolean diamondPierce;
		boolean loreLines;
		boolean noSpecialForCheap;
		boolean clampedSpecials;
		boolean vanillaPlain;
		int burntTicks;

		try {
			// мембрана: 0.025 против ванильных 0.05
			ItemStack floating = FletcherArrows.build(
				new ItemStack(Items.PHANTOM_MEMBRANE), new ItemStack(Items.STICK), new ItemStack(Items.COPPER_NUGGET));
			Arrow glider = new Arrow(level, 0.0D, 128.0D, 0.0D, floating, new ItemStack(Items.BOW));
			glide = Math.abs(glider.getGravity() - 0.025) < 1.0E-9
				&& Math.abs(glider.getGravity() * 2 - 0.05) < 1.0E-9;
			glider.discard();

			// блейз: стрела горит, цель горит 10 с (200 тиков) вместо ванильных 100
			ItemStack burning = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.BLAZE_ROD), new ItemStack(Items.COPPER_NUGGET));
			Arrow fireArrow = new Arrow(level, 0.0D, 128.0D, 0.0D, burning, new ItemStack(Items.BOW));
			lit = fireArrow.isOnFire();
			Pig burnt = pig(level, spawned);
			fireArrow.setDeltaMovement(1.0, 0.0, 0.0);
			float before = burnt.getHealth();
			hit(fireArrow, burnt);
			burntTicks = burnt.getRemainingFireTicks();
			ignites = burntTicks >= 190 && burnt.getHealth() < before;
			fireArrow.discard();

			// аметист: подсветка 8 с
			ItemStack glowing = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.AMETHYST_SHARD));
			Arrow glowArrow = new Arrow(level, 0.0D, 128.0D, 0.0D, glowing, new ItemStack(Items.BOW));
			Pig seen = pig(level, spawned);
			glowArrow.setDeltaMovement(1.0, 0.0, 0.0);
			hit(glowArrow, seen);
			glows = seen.hasEffect(MobEffects.GLOWING)
				&& seen.getEffect(MobEffects.GLOWING).getDuration() >= 150;
			glowArrow.discard();

			// ванильная стрела — точка отсчёта: своего толчка у неё нет
			Arrow reference = new Arrow(level, 0.0D, 128.0D, 0.0D, new ItemStack(Items.ARROW), new ItemStack(Items.BOW));
			Pig control = pig(level, spawned);
			reference.setDeltaMovement(1.0, 0.0, 0.0);
			hit(reference, control);
			vanillaPush = control.getDeltaMovement().horizontalDistance();
			reference.discard();
			vanillaPlain = !reference.isOnFire()
				&& Math.abs(reference.getGravity() - 0.05) < 1.0E-9
				&& reference.getPierceLevel() == 0;

			// кость: отбрасывание 2 уровня
			ItemStack bony = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.BONE), new ItemStack(Items.COPPER_NUGGET));
			Arrow knockArrow = new Arrow(level, 0.0D, 128.0D, 0.0D, bony, new ItemStack(Items.BOW));
			Pig pushed = pig(level, spawned);
			knockArrow.setDeltaMovement(1.0, 0.0, 0.0);
			hit(knockArrow, pushed);
			push = pushed.getDeltaMovement().horizontalDistance();
			knockArrow.discard();

			// второе попадание в кадры неуязвимости: урона нет — значит нет ни огня, ни подсветки.
			// Первая стрела заведомо сильнее второй, иначе ваниль пропустит урон разницей
			Pig guarded = pig(level, spawned);
			ItemStack heavy = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.DIAMOND));
			Arrow first = new Arrow(level, 0.0D, 128.0D, 0.0D, heavy, new ItemStack(Items.BOW));
			first.setDeltaMovement(1.0, 0.0, 0.0);
			float beforeGuard = guarded.getHealth();
			hit(first, guarded);
			boolean heavyLanded = guarded.getHealth() < beforeGuard;
			first.discard();
			// слабая стрела: бумага + бамбук + аметист = 1.0 урона (меньше 5 у первой), но с подделанным
			// горением — так проверяются обе половины эффектов, огонь и подсветка
			ItemStack weakGlow = FletcherArrows.build(
				new ItemStack(Items.PAPER), new ItemStack(Items.BAMBOO), new ItemStack(Items.AMETHYST_SHARD));
			CustomData.update(DataComponents.CUSTOM_DATA, weakGlow, root -> {
				CompoundTag values = root.getCompoundOrEmpty(FletcherArrows.NBT_ROOT).copy();
				values.putFloat(FletcherArrows.KEY_IGNITE, 10.0F);
				root.put(FletcherArrows.NBT_ROOT, values);
			});
			Arrow second = new Arrow(level, 0.0D, 128.0D, 0.0D, weakGlow, new ItemStack(Items.BOW));
			second.setDeltaMovement(1.0, 0.0, 0.0);
			hit(second, guarded);
			noEffectInIFrames = heavyLanded
				&& guarded.getRemainingFireTicks() == 0 && !guarded.hasEffect(MobEffects.GLOWING);
			second.discard();

			// скелет и раздатчик стреляют без владельца: огонь и подсветка обязаны работать, а вот
			// поджигать блок — нет (проверено выше)
			Pig wild = pig(level, spawned);
			Arrow ownerlessHeat = new Arrow(level, 0.0D, 128.0D, 0.0D, burning, new ItemStack(Items.BOW));
			ownerlessHeat.setDeltaMovement(1.0, 0.0, 0.0);
			hit(ownerlessHeat, wild);
			ownerlessBurns = wild.getRemainingFireTicks() >= 190;
			ownerlessHeat.discard();

			// попадание строго сверху не толкает (у ванилы в этом случае толчка тоже нет)
			Pig top = pig(level, spawned);
			Arrow downward = new Arrow(level, 0.0D, 128.0D, 0.0D, bony, new ItemStack(Items.BOW));
			downward.setDeltaMovement(0.0, 1.0, 0.0);
			hit(downward, top);
			noDownPush = top.getDeltaMovement().horizontalDistance() <= vanillaPush + 0.05;
			downward.discard();

			// кремень: поджигает блок, в который воткнулась (как огниво), но только у игрока и там,
			// где ему можно взаимодействовать
			FakePlayer owner = freshPlayer(server);
			level.setChunkForced(stone.getX() >> 4, stone.getZ() >> 4, true);
			level.setBlock(stone, Blocks.STONE.defaultBlockState(), 3);
			stonePlaced = true;
			ItemStack flinty = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.FLINT));
			Arrow flintArrow = new Arrow(level, 0.0D, 200.0D, 0.0D, flinty, new ItemStack(Items.BOW));
			flintArrow.setOwner(owner);
			hitBlock(flintArrow, new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false));
			firePlaced = level.getBlockState(stone.above()).getBlock() instanceof BaseFireBlock;
			level.removeBlock(stone.above(), false);
			flintArrow.discard();
			Arrow orphan = new Arrow(level, 0.0D, 200.0D, 0.0D, flinty, new ItemStack(Items.BOW));
			hitBlock(orphan, new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false));
			fireRespectsOwner = !(level.getBlockState(stone.above()).getBlock() instanceof BaseFireBlock);
			orphan.discard();

			// железный слиток: -50% урона, зато ломает блок прочностью до 10 (тяжёлое ядро — ровно 10,
			// предел) и расходуется. Твёрже (обсидиан, незерит, древние обломки, якорь возрождения,
			// усилённый сланец, эндер-сундук) и неломаемое он не берёт — стрела просто втыкается
			// и остаётся подбираемой, платить стрелой не за что.
			ItemStack crushing = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.IRON_INGOT));
			Arrow breaker = new Arrow(level, 0.0D, 200.0D, 0.0D, crushing, new ItemStack(Items.BOW));
			breaker.setOwner(owner);
			ItemLore crushingLore = crushing.get(DataComponents.LORE);
			ironHalves = Math.abs(damage(breaker) - 1.0D) < 1.0E-6D
				&& crushingLore != null
				&& "Урон: -50 %".equals(crushingLore.lines().getFirst().getString());
			level.setBlock(stone, Blocks.HEAVY_CORE.defaultBlockState(), 3);
			hitBlock(breaker, new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false));
			ironBreaks = level.getBlockState(stone).isAir();
			ironSpends = breaker.isRemoved();

			// бедрок: отрицательная прочность, блок цел, стрела не израсходована
			level.setBlock(stone, Blocks.BEDROCK.defaultBlockState(), 3);
			Arrow unbreakable = new Arrow(level, 0.0D, 200.0D, 0.0D, crushing, new ItemStack(Items.BOW));
			unbreakable.setOwner(owner);
			hitBlock(unbreakable, new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false));
			ironSparesUnbreakable = level.getBlockState(stone).is(Blocks.BEDROCK)
				&& !unbreakable.isRemoved();
			unbreakable.discard();

			// прочные блоки (прочность > 10): тоже целы и не списывают стрелу. Тег needs_diamond_tool
			// здесь отдельно не проверяется: в ванили все его блоки и так прочнее 10, он нужен
			// модовым/датапаковым блокам с низкой прочностью.
			boolean durableIntact = true;
			Block[] durable = {Blocks.OBSIDIAN, Blocks.CRYING_OBSIDIAN, Blocks.NETHERITE_BLOCK,
				Blocks.ANCIENT_DEBRIS, Blocks.RESPAWN_ANCHOR, Blocks.REINFORCED_DEEPSLATE, Blocks.ENDER_CHEST};
			for (Block block : durable) {
				level.setBlock(stone, block.defaultBlockState(), 3);
				Arrow toughArrow = new Arrow(level, 0.0D, 200.0D, 0.0D, crushing, new ItemStack(Items.BOW));
				toughArrow.setOwner(owner);
				hitBlock(toughArrow, new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false));
				if (!level.getBlockState(stone).is(block) || toughArrow.isRemoved()) {
					durableIntact = false;
				}
				toughArrow.discard();
			}
			ironSparesDurable = durableIntact;

			// без владельца (скелет, раздатчик) не ломается и обычный блок — иначе мир гриферили бы мобы.
			// Проверяем алмазным блоком: бедрок цел и так, проверка была бы пустой.
			level.setBlock(stone, Blocks.DIAMOND_BLOCK.defaultBlockState(), 3);
			Arrow unownedBreaker = new Arrow(level, 0.0D, 200.0D, 0.0D, crushing, new ItemStack(Items.BOW));
			hitBlock(unownedBreaker, new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false));
			ironRespectsOwner = level.getBlockState(stone).is(Blocks.DIAMOND_BLOCK)
				&& !unownedBreaker.isRemoved();
			unownedBreaker.discard();

			// защита: снаружи границы мира (та же ветка mayInteract, что и спавн-защита) и в приключении
			// с пустой рукой (blockActionRestricted) ломаемый блок остаётся целым, стрела — подбираемой
			double borderSize = level.getWorldBorder().getSize();
			level.getWorldBorder().setSize(100.0D);
			try {
				level.setBlock(stone, Blocks.DIAMOND_BLOCK.defaultBlockState(), 3);
				Arrow borderArrow = new Arrow(level, 0.0D, 200.0D, 0.0D, crushing, new ItemStack(Items.BOW));
				borderArrow.setOwner(owner);
				hitBlock(borderArrow, new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false));
				ironRespectsBorder = level.getBlockState(stone).is(Blocks.DIAMOND_BLOCK) && !borderArrow.isRemoved();
				borderArrow.discard();
			} finally {
				level.getWorldBorder().setSize(borderSize);
			}

			GameType gameModeBefore = owner.gameMode();
			owner.setGameMode(GameType.ADVENTURE);
			try {
				level.setBlock(stone, Blocks.DIAMOND_BLOCK.defaultBlockState(), 3);
				Arrow adventureArrow = new Arrow(level, 0.0D, 200.0D, 0.0D, crushing, new ItemStack(Items.BOW));
				adventureArrow.setOwner(owner);
				hitBlock(adventureArrow, new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false));
				ironRespectsAdventure = level.getBlockState(stone).is(Blocks.DIAMOND_BLOCK)
					&& !adventureArrow.isRemoved();
				adventureArrow.discard();
			} finally {
				owner.setGameMode(gameModeBefore);
			}

			// защита: слушатель BEFORE отменяет конкретный блок — блок цел, стрела не потрачена
			BlockPos vetoPos = new BlockPos(1002, 200, 1000);
			level.setBlock(vetoPos, Blocks.STONE.defaultBlockState(), 3);
			PlayerBlockBreakEvents.BEFORE.register((lvl, p, ppos, st, be) -> !ppos.equals(vetoPos));
			Arrow vetoArrow = new Arrow(level, 0.0D, 200.0D, 0.0D, crushing, new ItemStack(Items.BOW));
			vetoArrow.setOwner(owner);
			hitBlock(vetoArrow, new BlockHitResult(new Vec3(1002.5, 201.0, 1000.5), Direction.UP, vetoPos, false));
			ironRespectsVeto = level.getBlockState(vetoPos).is(Blocks.STONE) && !vetoArrow.isRemoved();
			vetoArrow.discard();
			level.setBlock(vetoPos, Blocks.AIR.defaultBlockState(), 3);

			// улей: путь с BeehiveBlockEntity (выпуск пчёл, соседи, злость, достижение) не должен
			// падать; пчёл в тестовом улье нет, поэтому проверяем сам проход и разрушение блока
			BlockPos nestPos = new BlockPos(1004, 200, 1000);
			level.setBlock(nestPos, Blocks.BEE_NEST.defaultBlockState(), 3);
			Arrow nestArrow = new Arrow(level, 0.0D, 200.0D, 0.0D, crushing, new ItemStack(Items.BOW));
			nestArrow.setOwner(owner);
			hitBlock(nestArrow, new BlockHitResult(new Vec3(1004.5, 201.0, 1000.5), Direction.UP, nestPos, false));
			beeNestBreaks = level.getBlockState(nestPos).isAir() && nestArrow.isRemoved();
			nestArrow.discard();
			level.setBlock(nestPos, Blocks.AIR.defaultBlockState(), 3);

			// ветер: взрыв ветра вместо попадания — камень цел (TRIGGER), стрела уничтожена.
			// Сущность-цель не проверяем: свежие сущности до онбординга секций не видны взрыву
			// (та же причина, что у дропа), поэтому проверяем ключ, поле миксина и сам факт взрыва
			ItemStack gale = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.IRON_NUGGET),
				new ItemStack(Items.WIND_CHARGE));
			level.setBlock(stone, Blocks.STONE.defaultBlockState(), 3);
			Arrow windArrow = new Arrow(level, 0.0D, 201.0D, 0.0D, gale, new ItemStack(Items.BOW));
			windArrow.setOwner(owner);
			Field windFlag = AbstractArrow.class.getDeclaredField("fletcher$wind");
			windFlag.setAccessible(true);
			hitBlock(windArrow, new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false));
			// калькулятор должен быть именно из WindCharge: у базового отбрасывание 1.0, у него 1.22
			Pig windTarget = pig(level, spawned);
			float windKnockback = WindChargeInvoker.fletcher$windCalculator().getKnockbackMultiplier(windTarget);
			float baseKnockback = AbstractWindCharge.EXPLOSION_DAMAGE_CALCULATOR.getKnockbackMultiplier(windTarget);
			windPushes = windFlag.getBoolean(windArrow) && windArrow.isRemoved()
				&& level.getBlockState(stone).is(Blocks.STONE) && windKnockback > baseKnockback;
			windArrow.discard();
			level.setBlock(stone, Blocks.AIR.defaultBlockState(), 3);

			// слизь: два отскока от блока, третий раз — обычное застревание
			ItemStack bouncy = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.IRON_NUGGET),
				new ItemStack(Items.SLIME_BALL));
			level.setBlock(stone, Blocks.STONE.defaultBlockState(), 3);
			Arrow springy = new Arrow(level, 1000.5D, 201.0D, 1000.5D, bouncy, new ItemStack(Items.BOW));
			BlockHitResult floor = new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false);
			springy.setDeltaMovement(0.0D, -1.0D, 0.0D);
			hitBlock(springy, floor);
			double firstBounce = springy.getDeltaMovement().y;
			boolean firstAirborne = !inGround(springy);
			// обратный ход: к следующему касанию стрела летит вниз уже медленнее (0.7 от отскока)
			springy.setDeltaMovement(0.0D, -0.7D, 0.0D);
			hitBlock(springy, floor);
			double secondBounce = springy.getDeltaMovement().y;
			boolean secondAirborne = !inGround(springy);
			hitBlock(springy, floor);
			ricochetBounces = firstAirborne && secondAirborne
				&& firstBounce > 0.5D && secondBounce > 0.3D && secondBounce < firstBounce
				&& inGround(springy) && springy.getDeltaMovement().lengthSqr() < 1.0E-6;
			springy.discard();
			level.setBlock(stone, Blocks.AIR.defaultBlockState(), 3);

			// смола: Slowness II на 3 с — обычный зельевой эффект, клиент рисует сам
			ItemStack sticky = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.RESIN_CLUMP));
			Arrow slowArrow = new Arrow(level, 0.0D, 128.0D, 0.0D, sticky, new ItemStack(Items.BOW));
			Pig slowed = pig(level, spawned);
			slowArrow.setDeltaMovement(1.0, 0.0, 0.0);
			hit(slowArrow, slowed);
			resinSlows = slowed.hasEffect(MobEffects.SLOWNESS)
				&& slowed.getEffect(MobEffects.SLOWNESS).getAmplifier() == 1
				&& slowed.getEffect(MobEffects.SLOWNESS).getDuration() >= 50
				&& slowed.getEffect(MobEffects.SLOWNESS).getDuration() <= 100;
			slowArrow.discard();

			// призмарин: +50% по тегу #aquatic, на суше — обычная стрела; в воде инерция 1.0
			ItemStack watery = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.PRISMARINE_SHARD));
			LivingEntity squid = EntityTypes.SQUID.create(level, EntitySpawnReason.COMMAND);
			squid.setPos(10.5D, 128.0D, 10.5D);
			level.addFreshEntity(squid);
			spawned.add(squid);
			Pig dry = pig(level, spawned);
			Arrow waterArrow = new Arrow(level, 0.0D, 128.0D, 0.0D, watery, new ItemStack(Items.BOW));
			waterArrow.setDeltaMovement(1.0, 0.0, 0.0);
			float squidBefore = squid.getHealth();
			hit(waterArrow, squid);
			float squidLoss = squidBefore - squid.getHealth();
			float waterInertiaValue = waterInertia(waterArrow);
			// база после попадания возвращена: иначе следующая цель пробоя получила бы +50% тоже
			boolean aquaRestored = Math.abs(damage(waterArrow) - FletcherArrows.BASE_DAMAGE) < 1.0E-6F;
			waterArrow.discard();
			Arrow landArrow = new Arrow(level, 0.0D, 128.0D, 0.0D, watery, new ItemStack(Items.BOW));
			landArrow.setDeltaMovement(1.0, 0.0, 0.0);
			float dryBefore = dry.getHealth();
			hit(landArrow, dry);
			float dryLoss = dryBefore - dry.getHealth();
			landArrow.discard();
			aquaHitsWater = squidLoss > dryLoss + 0.5F
				&& Math.abs(waterInertiaValue - 1.0F) < 1.0E-6F && aquaRestored;

			// эхо-осколок: сонар подсвечивает цель. Площадь до онбординга секций не видна, поэтому
			// проверяем прямую цель, которую миксин красит без запроса
			ItemStack echoy = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.IRON_NUGGET),
				new ItemStack(Items.ECHO_SHARD));
			Arrow sonarArrow = new Arrow(level, 0.0D, 128.0D, 0.0D, echoy, new ItemStack(Items.BOW));
			Pig pinged = pig(level, spawned);
			sonarArrow.setDeltaMovement(1.0, 0.0, 0.0);
			hit(sonarArrow, pinged);
			sonarGlows = pinged.hasEffect(MobEffects.GLOWING)
				&& pinged.getEffect(MobEffects.GLOWING).getDuration() >= 90;
			sonarArrow.discard();

			// снежок: тушит огонь в 3×3 вокруг блока и снимает горение с цели
			ItemStack snowy = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.IRON_NUGGET),
				new ItemStack(Items.SNOWBALL));
			level.setBlock(stone, Blocks.STONE.defaultBlockState(), 3);
			BlockPos fireA = stone.above();
			BlockPos fireB = stone.above().east();
			level.setBlock(fireA, Blocks.FIRE.defaultBlockState(), 3);
			level.setBlock(fireB, Blocks.FIRE.defaultBlockState(), 3);
			Arrow snowArrow = new Arrow(level, 0.0D, 201.0D, 0.0D, snowy, new ItemStack(Items.BOW));
			hitBlock(snowArrow, new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false));
			boolean blockFireOut = level.getBlockState(fireA).isAir() && level.getBlockState(fireB).isAir();
			snowArrow.discard();
			Pig burningPig = pig(level, spawned);
			burningPig.igniteForSeconds(10.0F);
			Arrow snowEntity = new Arrow(level, 0.0D, 128.0D, 0.0D, snowy, new ItemStack(Items.BOW));
			snowEntity.setDeltaMovement(1.0, 0.0, 0.0);
			hit(snowEntity, burningPig);
			snowExtinguishes = blockFireOut && burningPig.getRemainingFireTicks() == 0;
			snowEntity.discard();
			level.setBlock(fireA, Blocks.AIR.defaultBlockState(), 3);
			level.setBlock(fireB, Blocks.AIR.defaultBlockState(), 3);
			level.setBlock(stone, Blocks.AIR.defaultBlockState(), 3);

			// ближний выстрел: цель ближе 3 блоков к стрелку-игроку — половина урона.
			// Наконечник — кремень: база ровно 2.0, иначе округление вверх спутает сравнение
			ItemStack closeStack = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.FLINT));
			Pig nearPig = pig(level, spawned);
			nearPig.setPos(owner.getX() + 1.0D, owner.getY(), owner.getZ());
			Pig farPig = pig(level, spawned);
			farPig.setPos(owner.getX() + 5.0D, owner.getY(), owner.getZ());
			Arrow closeArrow = new Arrow(level, 0.0D, 128.0D, 0.0D, closeStack, new ItemStack(Items.BOW));
			closeArrow.setOwner(owner);
			closeArrow.setDeltaMovement(1.0, 0.0, 0.0);
			float nearBefore = nearPig.getHealth();
			hit(closeArrow, nearPig);
			float nearLoss = nearBefore - nearPig.getHealth();
			closeArrow.discard();
			Arrow farArrow = new Arrow(level, 0.0D, 128.0D, 0.0D, closeStack, new ItemStack(Items.BOW));
			farArrow.setOwner(owner);
			farArrow.setDeltaMovement(1.0, 0.0, 0.0);
			float farBefore = farPig.getHealth();
			hit(farArrow, farPig);
			float farLoss = farBefore - farPig.getHealth();
			farArrow.discard();

			// правило действует и на ванильную стрелу: проверка по владельцу, а не по предмету
			Pig nearVanilla = pig(level, spawned);
			nearVanilla.setPos(owner.getX() + 1.0D, owner.getY(), owner.getZ());
			Pig farVanilla = pig(level, spawned);
			farVanilla.setPos(owner.getX() + 5.0D, owner.getY(), owner.getZ());
			Arrow nearPlain = new Arrow(level, 0.0D, 128.0D, 0.0D,
				new ItemStack(Items.ARROW), new ItemStack(Items.BOW));
			nearPlain.setOwner(owner);
			nearPlain.setDeltaMovement(1.0, 0.0, 0.0);
			float nearPlainBefore = nearVanilla.getHealth();
			hit(nearPlain, nearVanilla);
			float nearPlainLoss = nearPlainBefore - nearVanilla.getHealth();
			nearPlain.discard();
			Arrow farPlain = new Arrow(level, 0.0D, 128.0D, 0.0D,
				new ItemStack(Items.ARROW), new ItemStack(Items.BOW));
			farPlain.setOwner(owner);
			farPlain.setDeltaMovement(1.0, 0.0, 0.0);
			float farPlainBefore = farVanilla.getHealth();
			hit(farPlain, farVanilla);
			float farPlainLoss = farPlainBefore - farVanilla.getHealth();
			farPlain.discard();
			closeRangeHalves = nearLoss > 0.0F && Math.abs(farLoss - nearLoss * 2.0F) < 1.0E-3F
				&& nearPlainLoss > 0.0F
				&& Math.abs(farPlainLoss - nearPlainLoss * 2.0F) < 1.0E-3F;

			// настоящий полёт: проверяется не только прямой вызов onHitBlock, но и то, что стрела
			// долетает сама, ломает блок и исчезает в тике попадания. Столб над целью чистим:
			// на тестовом мире с высоким рельефом стрела иначе воткнулась бы в него.
			for (int y = stone.getY() + 1; y <= 206; y++) {
				level.setBlock(new BlockPos(stone.getX(), y, stone.getZ()), Blocks.AIR.defaultBlockState(), 3);
			}
			level.setBlock(stone, Blocks.DIAMOND_BLOCK.defaultBlockState(), 3);
			Arrow flying = new Arrow(level, 1000.5D, 206.0D, 1000.5D, crushing, new ItemStack(Items.BOW));
			flying.setOwner(owner);
			flying.shoot(0.0D, -1.0D, 0.0D, 1.5F, 0.0F);
			for (int i = 0; i < 20 && !flying.isRemoved(); i++) {
				flying.tick();
			}
			ironFlight = level.getBlockState(stone).isAir() && flying.isRemoved();

			// дроп не проверяем: ручной tick стрелы не онбордит секции сущностей чанка, поэтому
			// только что выпавший ItemEntity не виден ни getAllEntities, ни getEntitiesOfClass;
			// сам вызов destroyBlock(..., true) — ванильный

			// порох: взрыв по блоку, стрела уничтожается. Блоки ломает всегда, даже при
			// mobGriefing=false — для этого используется ExplosionInteraction.BLOCK, а не MOB.
			boolean griefBefore = level.getGameRules().get(GameRules.MOB_GRIEFING);
			level.getGameRules().set(GameRules.MOB_GRIEFING, false, level.getServer());
			ItemStack explosiveArrow = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.IRON_NUGGET),
				new ItemStack(Items.GUNPOWDER));
			try {
				level.setBlock(stone, Blocks.DIRT.defaultBlockState(), 3);
				Arrow bomb = new Arrow(level, 0.0D, 200.0D, 0.0D, explosiveArrow, new ItemStack(Items.BOW));
				bomb.setOwner(owner);
				hitBlock(bomb, new BlockHitResult(new Vec3(1000.5, 201.0, 1000.5), Direction.UP, stone, false));
				explodesBlock = level.getBlockState(stone).isAir() && bomb.isRemoved();
			} finally {
				level.getGameRules().set(GameRules.MOB_GRIEFING, griefBefore, level.getServer());
			}

			// порох в реальном полёте: стрела сама долетает, взрывается, блок исчезает
			level.setBlock(stone, Blocks.DIRT.defaultBlockState(), 3);
			Arrow bombFlight = new Arrow(level, 1000.5D, 206.0D, 1000.5D, explosiveArrow, new ItemStack(Items.BOW));
			bombFlight.setOwner(owner);
			bombFlight.shoot(0.0D, -1.0D, 0.0D, 1.5F, 0.0F);
			for (int i = 0; i < 20 && !bombFlight.isRemoved(); i++) {
				bombFlight.tick();
			}
			explodesFlight = level.getBlockState(stone).isAir() && bombFlight.isRemoved();

			// порох по сущности: взрыв происходит в точке попадания, стрела уничтожена.
			// Урон свинье не проверяем: до первого тика секции сущностей скрыты от запросов взрыва,
			// поэтому взрыв проверяем по блоку под свиньёй (ванильный урон взрыва — не наша логика).
			level.setBlock(stone, Blocks.DIRT.defaultBlockState(), 3);
			Pig bombTarget = pig(level, spawned);
			bombTarget.setPos(1000.5, 201.0, 1000.5);
			Arrow bombEntity = new Arrow(level, 1000.5D, 201.0D, 1000.5D, explosiveArrow, new ItemStack(Items.BOW));
			bombEntity.setOwner(owner);
			hit(bombEntity, bombTarget);
			explodesEntity = bombEntity.isRemoved() && level.getBlockState(stone).isAir();
			bombEntity.discard();

			// огненный порох: горящее древко включает огонь в самом взрыве. Проверяем и ключ,
			// и поле миксина: ключ без чтения в applySpec ничего бы не значил
			ItemStack fieryArrow = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.BLAZE_ROD), new ItemStack(Items.IRON_NUGGET),
				new ItemStack(Items.GUNPOWDER));
			Arrow fieryBomb = new Arrow(level, 0.0D, 200.0D, 0.0D, fieryArrow, new ItemStack(Items.BOW));
			Arrow plainBomb = new Arrow(level, 0.0D, 200.0D, 0.0D, explosiveArrow, new ItemStack(Items.BOW));
			Field fireFlag = AbstractArrow.class.getDeclaredField("fletcher$explodeFire");
			fireFlag.setAccessible(true);
			explodesFireWire = FletcherArrows.explodesFire(fieryArrow) && fireFlag.getBoolean(fieryBomb)
				&& !FletcherArrows.explodesFire(explosiveArrow) && !fireFlag.getBoolean(plainBomb);
			fieryBomb.discard();
			plainBomb.discard();

			// и сам взрыв: над платформой из земли на камне огненный порох обязан оставить огонь.
			// Это проверяет именно вызов взрыва с fire=true, а не только NBT/поле.
			// createFire бросает 1/3 на каждую выжженную клетку (~9 штук), поэтому пробуем
			// несколько раз: иначе тест падал бы на «не повезло» примерно в 3 % прогонов
			BlockPos fireBase = stone.above(2);
			Vec3 fireCenter = new Vec3(fireBase.getX() + 0.5D, fireBase.getY() + 1.5D, fireBase.getZ() + 0.5D);
			boolean fireLeft = false;
			for (int attempt = 0; attempt < 4 && !fireLeft; attempt++) {
				for (int dx = -4; dx <= 4; dx++) {
					for (int dz = -4; dz <= 4; dz++) {
						level.setBlock(fireBase.offset(dx, -1, dz), Blocks.STONE.defaultBlockState(), 3);
						level.setBlock(fireBase.offset(dx, 0, dz), Blocks.DIRT.defaultBlockState(), 3);
						for (int dy = 1; dy <= 3; dy++) {
							level.setBlock(fireBase.offset(dx, dy, dz), Blocks.AIR.defaultBlockState(), 3);
						}
					}
				}
				Arrow fireBomb = new Arrow(level, fireCenter.x, fireCenter.y, fireCenter.z,
					fieryArrow, new ItemStack(Items.BOW));
				fireBomb.setOwner(owner);
				hitBlock(fireBomb, new BlockHitResult(fireCenter, Direction.UP, fireBase, false));
				for (int dx = -4; dx <= 4 && !fireLeft; dx++) {
					for (int dy = -1; dy <= 3 && !fireLeft; dy++) {
						for (int dz = -4; dz <= 4; dz++) {
							if (level.getBlockState(fireBase.offset(dx, dy, dz)).getBlock() instanceof BaseFireBlock) {
								fireLeft = true;
								break;
							}
						}
					}
				}
			}
			// убираем площадку вместе с огнём
			for (int dx = -4; dx <= 4; dx++) {
				for (int dz = -4; dz <= 4; dz++) {
					for (int dy = -1; dy <= 3; dy++) {
						level.setBlock(fireBase.offset(dx, dy, dz), Blocks.AIR.defaultBlockState(), 3);
					}
				}
			}
			explodesFireWire &= fireLeft;

			// мембрана + порох: взрыв обычный, свойство «почти не падает» остаётся
			ItemStack glidingBomb = FletcherArrows.build(
				new ItemStack(Items.PHANTOM_MEMBRANE), new ItemStack(Items.STICK), new ItemStack(Items.IRON_NUGGET),
				new ItemStack(Items.GUNPOWDER));
			explodesFireWire = explodesFireWire && !FletcherArrows.explodesFire(glidingBomb)
				&& Math.abs(FletcherArrows.gravityOf(glidingBomb) - 0.025F) < 1.0E-6F;

			// алмазный наконечник теперь добирается до потолка пробивания
			ItemStack sniper = FletcherArrows.build(
				new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.DIAMOND));
			diamondPierce = FletcherArrows.pierceOf(sniper) == 3;

			// лор: три строки чисел + строка на каждую часть со свойством
			ItemStack described = FletcherArrows.build(
				new ItemStack(Items.PHANTOM_MEMBRANE), new ItemStack(Items.BLAZE_ROD), new ItemStack(Items.FLINT));
			ItemLore lore = described.get(DataComponents.LORE);
			loreLines = lore != null && lore.lines().size() == 6;
			noSpecialForCheap = FletcherArrows.specialLabelOf(new ItemStack(Items.BAMBOO)).isEmpty()
				&& FletcherArrows.specialLabelOf(new ItemStack(Items.PAPER)).isEmpty()
				&& FletcherArrows.specialLabelOf(new ItemStack(Items.STICK)).isEmpty()
				&& !FletcherArrows.specialLabelOf(new ItemStack(Items.BLAZE_ROD)).isEmpty();

			// подделанные спецсвойства зажимаются по честным потолкам
			ItemStack forgedSpecial = forgedArrow(FletcherArrows.BASE_DRAG, FletcherArrows.BASE_DAMAGE, 0);
			CustomData.update(DataComponents.CUSTOM_DATA, forgedSpecial, root -> {
				CompoundTag values = new CompoundTag();
				values.putFloat(FletcherArrows.KEY_IGNITE, 999.0F);
				values.putFloat(FletcherArrows.KEY_GRAVITY, 0.0001F);
				values.putInt(FletcherArrows.KEY_GLOW, 99_999);
				values.putFloat(FletcherArrows.KEY_KNOCKBACK, 99.0F);
				values.putInt(FletcherArrows.KEY_SLOW, 99_999);
				values.putInt(FletcherArrows.KEY_BOUNCE, 99);
				root.put(FletcherArrows.NBT_ROOT, values);
			});
			clampedSpecials = FletcherArrows.igniteOf(forgedSpecial) == 30.0F
				&& Math.abs(FletcherArrows.gravityOf(forgedSpecial) - 0.005F) < 1.0E-6F
				&& FletcherArrows.glowOf(forgedSpecial) == 1200
				&& Math.abs(FletcherArrows.knockbackOf(forgedSpecial) - 2.0F) < 1.0E-6F
				&& FletcherArrows.slowOf(forgedSpecial) == 100
				&& FletcherArrows.bouncesOf(forgedSpecial) == FletcherArrows.MAX_BOUNCES;
		} finally {
			for (Entity entity : spawned) {
				entity.discard();
			}
			if (stonePlaced) {
				level.removeBlock(stone.above(), false);
				level.removeBlock(stone, false);
				// ловит только дроп, попавший в уже видимые секции (например, от прошлого прогона);
				// свежий дроп этого прогона до онбординга секций здесь не виден
				for (Entity entity : level.getAllEntities()) {
					if (entity instanceof ItemEntity item
						&& item.position().distanceToSqr(1000.5D, 200.5D, 1000.5D) < 64.0D) {
						item.discard();
					}
				}
				level.setChunkForced(stone.getX() >> 4, stone.getZ() >> 4, false);
			}
		}

		LOGGER.info("Fletcher: свойства — мембрана {}, блейз горит {}, цель горит {} тиков, аметист {}, "
				+ "кость толчок {} (ванильная {}), кадры неуязвимости {}, без владельца поджигает {}, "
				+ "сверху не толкает {}, кремень огонь {}, без владельца огня нет {}, "
				+ "слиток -50% {}, слиток ломает {}, слиток расходуется {}, неломаемое цело {}, прочное цело {}, "
				+ "без владельца не ломает {}, граница мира {}, приключение {}, вето {}, улей {}, в полёте {}, "
				+ "порох блок {}, порох сущность {}, порох полёт {}, огненный взрыв {}, "
				+ "алмаз пробивание {}, лор {}, без свойств у дешёвых {}, зажим подделки {}, "
				+ "ветер {}, слизь {}, смола {}, призмарин {}, сонар {}, снежок {}, ближний {}, "
				+ "обычная стрела {}",
			ok(glide), ok(lit), burntTicks, ok(glows), push, vanillaPush, ok(noEffectInIFrames),
			ok(ownerlessBurns), ok(noDownPush), ok(firePlaced), ok(fireRespectsOwner),
			ok(ironHalves), ok(ironBreaks), ok(ironSpends), ok(ironSparesUnbreakable),
			ok(ironSparesDurable), ok(ironRespectsOwner), ok(ironRespectsBorder), ok(ironRespectsAdventure),
			ok(ironRespectsVeto), ok(beeNestBreaks), ok(ironFlight), ok(explodesBlock), ok(explodesEntity), ok(explodesFlight), ok(explodesFireWire),
			ok(diamondPierce), ok(loreLines), ok(noSpecialForCheap), ok(clampedSpecials),
			ok(windPushes), ok(ricochetBounces), ok(resinSlows), ok(aquaHitsWater),
			ok(sonarGlows), ok(snowExtinguishes), ok(closeRangeHalves),
			ok(vanillaPlain));
		return glide && lit && ignites && glows && push > vanillaPush + 0.5 && noEffectInIFrames
			&& ownerlessBurns && noDownPush && firePlaced && fireRespectsOwner
			&& ironHalves && ironBreaks && ironSpends && ironSparesUnbreakable && ironSparesDurable
			&& ironRespectsOwner && ironRespectsBorder && ironRespectsAdventure && ironRespectsVeto
			&& beeNestBreaks && ironFlight
			&& explodesBlock && explodesEntity && explodesFlight && explodesFireWire
			&& windPushes && ricochetBounces && resinSlows && aquaHitsWater
			&& sonarGlows && snowExtinguishes && closeRangeHalves
			&& diamondPierce && loreLines && noSpecialForCheap && clampedSpecials && vanillaPlain;
	}

	/**
	 * Колчан: мешок → предмет с пятью слотами, выбор ПКМ, забор ЛКМ, стрельба и расход из активного
	 * слота, креатив/«Бесконечность», пустой слот и работа только в хотбаре.
	 */
	private static boolean quiverTest(MinecraftServer server) throws Exception {
		ServerLevel level = server.overworld();
		FakePlayer player = freshPlayer(server);

		// создание: мешок → колчан, имя, модель для ресурспака, пустые слоты
		ItemStack emptyBundle = new ItemStack(Items.BUNDLE);
		boolean canConvert = Quiver.canConvert(emptyBundle);
		ItemStack quiver = Quiver.create();
		boolean created = canConvert && Quiver.isQuiver(quiver)
			&& Quiver.NAME.equals(quiver.get(DataComponents.ITEM_NAME).getString())
			&& quiver.get(DataComponents.CUSTOM_MODEL_DATA) != null
			&& quiver.get(DataComponents.CUSTOM_MODEL_DATA).strings().contains("quiver")
			&& Quiver.active(quiver) == 0
			&& Quiver.contents(quiver).stream().allMatch(ItemStack::isEmpty)
			&& !Quiver.canConvert(quiver)
			&& !Quiver.canConvert(new ItemStack(Items.ARROW));

			// мешок не должен складывать предметы в BUNDLE_CONTENTS мимо пяти слотов:
			// оба инвентарных жеста — «мешок на курсоре» и «стрела на мешок»
			SimpleContainer bundleSlot = new SimpleContainer(new ItemStack(Items.ARROW, 3));
			Slot otherSlot = new Slot(bundleSlot, 0, 0, 0);
			ItemStack[] accessValue = {new ItemStack(Items.DIRT)};
			SlotAccess access = SlotAccess.of(() -> accessValue[0], stack -> accessValue[0] = stack);
			boolean bundleStoreBlocked = !((BundleItem) quiver.getItem()).overrideStackedOnOther(
				quiver, otherSlot, ClickAction.PRIMARY, player)
				&& !((BundleItem) quiver.getItem()).overrideOtherStackedOnMe(
					quiver, new ItemStack(Items.ARROW, 3), otherSlot, ClickAction.PRIMARY, player, access)
				&& quiver.get(DataComponents.BUNDLE_CONTENTS).isEmpty()
				&& bundleSlot.getItem(0).getCount() == 3
				&& accessValue[0].is(Items.DIRT);

		// содержимое: только стрелы, всё сохраняется в предмете
		QuiverInventory inventory = new QuiverInventory(quiver);
		ItemStack fletcherArrow = FletcherArrows.build(
			new ItemStack(Items.FEATHER), new ItemStack(Items.STICK), new ItemStack(Items.IRON_NUGGET));
		inventory.setItem(0, fletcherArrow.copyWithCount(4));
		inventory.setItem(2, new ItemStack(Items.ARROW, 10));
		boolean arrowsOnly = !inventory.canPlaceItem(0, new ItemStack(Items.DIRT))
			&& inventory.canPlaceItem(0, new ItemStack(Items.ARROW));
		QuiverInventory reopened = new QuiverInventory(quiver);
		boolean persisted = reopened.getItem(0).getCount() == 4
			&& reopened.getItem(2).getCount() == 10
			&& reopened.getItem(1).isEmpty()
			&& Quiver.active(quiver) == 0;

		// ПКМ выбирает слот и ничего не перекладывает, ЛКМ забирает и возвращает стак
		QuiverMenu menu = new QuiverMenu(0, player.getInventory(), reopened);
		menu.setCarried(ItemStack.EMPTY);
		menu.clicked(2, 1, ContainerInput.PICKUP, player);
		boolean selected = Quiver.active(quiver) == 2
			&& reopened.getItem(2).getCount() == 10
			&& menu.getCarried().isEmpty();
		menu.clicked(0, 0, ContainerInput.PICKUP, player);
		boolean picked = menu.getCarried().getCount() == 4 && reopened.getItem(0).isEmpty();
		menu.clicked(0, 0, ContainerInput.PICKUP, player);
		boolean returned = menu.getCarried().isEmpty() && reopened.getItem(0).getCount() == 4;
		// shift-click из колчана в инвентарь
		menu.clicked(2, 0, ContainerInput.QUICK_MOVE, player);
		boolean shiftOut = reopened.getItem(2).isEmpty() && countArrows(player) == 10;

		// драг и SWAP: только стрелы, стак доливается
		menu.setCarried(new ItemStack(Items.ARROW, 5));
		menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ContainerInput.QUICK_CRAFT, player);
		menu.clicked(1, AbstractContainerMenu.getQuickcraftMask(1, 0), ContainerInput.QUICK_CRAFT, player);
		menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(2, 0), ContainerInput.QUICK_CRAFT, player);
		boolean dragIn = reopened.getItem(1).getCount() == 5 && menu.getCarried().isEmpty();
		player.getInventory().setItem(0, new ItemStack(Items.ARROW, 6));
		menu.clicked(3, 0, ContainerInput.SWAP, player);
		boolean swapIn = reopened.getItem(3).getCount() == 6 && player.getInventory().getItem(0).isEmpty();
		player.getInventory().setItem(0, ItemStack.EMPTY);
		menu.setCarried(new ItemStack(Items.DIRT, 2));
		menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ContainerInput.QUICK_CRAFT, player);
		menu.clicked(4, AbstractContainerMenu.getQuickcraftMask(1, 0), ContainerInput.QUICK_CRAFT, player);
		menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(2, 0), ContainerInput.QUICK_CRAFT, player);
		boolean dragJunk = reopened.getItem(4).isEmpty() && menu.getCarried().getCount() == 2;
		menu.setCarried(ItemStack.EMPTY);

		// стрельба: колчан в хотбаре, активная стрела с уроном 3, обычные стрелы в инвентаре
		player.getInventory().clearContent();
		player.getInventory().setItem(3, quiver);
		player.getInventory().setItem(9, new ItemStack(Items.ARROW, 7));
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.BOW));
		Quiver.setActive(quiver, 0);

		ItemStack bow = player.getMainHandItem();
		ItemStack projectile = player.getProjectile(bow);
		boolean quiverProjectile = Quiver.sourceSlot(projectile) == 3
			&& Math.abs(FletcherArrows.baseDamageOf(projectile) - 3.0F) < 1.0E-6F
			&& projectile.getCount() == 4;

		// расход: useAmmo режет копию, а колчан должен уменьшиться ровно на одну стрелу
		Method useAmmo = ProjectileWeaponItem.class.getDeclaredMethod("useAmmo",
			ItemStack.class, ItemStack.class, LivingEntity.class, boolean.class);
		useAmmo.setAccessible(true);
		ItemStack used = (ItemStack) useAmmo.invoke(null, bow, projectile, player, false);
		boolean consumed = used.getCount() == 1
			&& Quiver.sourceSlot(used) == -1
			&& Math.abs(FletcherArrows.baseDamageOf(used) - 3.0F) < 1.0E-6F
			&& Quiver.contents(quiver).get(0).getCount() == 3;

		// креатив: стрела уходит бесплатно, как в ванили
		GameType before = player.gameMode();
		player.setGameMode(GameType.CREATIVE);
		ItemStack creativeProjectile = player.getProjectile(bow);
		ItemStack free = (ItemStack) useAmmo.invoke(null, bow, creativeProjectile, player, false);
		boolean noConsume = free.get(DataComponents.INTANGIBLE_PROJECTILE) != null
			&& Quiver.contents(quiver).get(0).getCount() == 3;
		player.setGameMode(before);

		// активный слот пуст → обычные стрелы из инвентаря (читаем предмет, чтобы не откатить расход)
		var current = Quiver.contents(quiver);
		current.set(1, ItemStack.EMPTY);
		current.set(4, ItemStack.EMPTY);
		Quiver.write(quiver, current, 1);
		ItemStack fallback = player.getProjectile(bow);
		boolean fallbackLoose = Quiver.sourceSlot(fallback) == -1
			&& fallback.is(Items.ARROW) && fallback.getCount() == 7;

		// колчан в основном инвентаре (не хотбар) не работает
		player.getInventory().setItem(3, ItemStack.EMPTY);
		player.getInventory().setItem(10, quiver);
		Quiver.setActive(quiver, 0);
		ItemStack outside = player.getProjectile(bow);
		boolean hotbarOnly = Quiver.sourceSlot(outside) == -1;
		player.getInventory().setItem(10, ItemStack.EMPTY);
		player.getInventory().setItem(3, quiver);

		// полный путь: releaseUsing попадает в getProjectile → draw → useAmmo
		player.getInventory().setItem(9, new ItemStack(Items.ARROW, 7));
		int remaining = bow.getItem().getUseDuration(bow, player) - 20;
		boolean shot = ((BowItem) bow.getItem()).releaseUsing(bow, level, player, remaining);
		boolean releaseConsumed = shot
			&& Quiver.contents(quiver).get(0).getCount() == 2
			&& countArrows(player) == 7;

		// арбалет: зарядка идёт своим путём через CHARGED_PROJECTILES, а не через releaseUsing
		ItemStack crossbow = new ItemStack(Items.CROSSBOW);
		player.setItemInHand(InteractionHand.MAIN_HAND, crossbow);
		Method tryLoad = CrossbowItem.class.getDeclaredMethod("tryLoadProjectiles", LivingEntity.class, ItemStack.class);
		tryLoad.setAccessible(true);
		boolean loaded = (boolean) tryLoad.invoke(null, player, crossbow);
		ChargedProjectiles charged = crossbow.get(DataComponents.CHARGED_PROJECTILES);
		List<ItemStack> chargedCopies = charged == null ? List.of() : charged.itemCopies().toList();
		ItemStack chargedArrow = chargedCopies.isEmpty() ? ItemStack.EMPTY : chargedCopies.get(0);
		boolean crossbowOk = loaded && CrossbowItem.isCharged(crossbow)
			&& chargedArrow.getCount() == 1
			&& Quiver.sourceSlot(chargedArrow) == -1
			&& Math.abs(FletcherArrows.baseDamageOf(chargedArrow) - 3.0F) < 1.0E-6F
			&& chargedArrow.get(DataComponents.INTANGIBLE_PROJECTILE) == null
			&& Quiver.contents(quiver).get(0).getCount() == 1;

		// Multishot: один расход из колчана, три снаряда, лишние — INTANGIBLE
		ItemStack multishot = new ItemStack(Items.CROSSBOW);
		ItemEnchantments.Mutable enchants = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
		enchants.set(server.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.MULTISHOT), 1);
		multishot.set(DataComponents.ENCHANTMENTS, enchants.toImmutable());
		player.setItemInHand(InteractionHand.MAIN_HAND, multishot);
		boolean multiLoaded = (boolean) tryLoad.invoke(null, player, multishot);
		ChargedProjectiles multi = multishot.get(DataComponents.CHARGED_PROJECTILES);
		List<ItemStack> multiCopies = multi == null ? List.of() : multi.itemCopies().toList();
		boolean multishotOk = multiLoaded && multi != null && multiCopies.size() == 3
			&& multiCopies.get(0).get(DataComponents.INTANGIBLE_PROJECTILE) == null
			&& multiCopies.get(1).get(DataComponents.INTANGIBLE_PROJECTILE) != null
			&& multiCopies.get(2).get(DataComponents.INTANGIBLE_PROJECTILE) != null
			&& Quiver.contents(quiver).get(0).isEmpty();

		// уничтожение (лава/огонь/кактус): CONTAINER очищается, содержимое уходит в ItemUtils.
		// Свежие ItemEntity в этом прогоне ещё не видны запросам (до онбординга секций), поэтому
		// проверяем очистку при уничтожении и извлечение содержимого отдельно, а не ловим дроп
		// через getEntitiesOfClass.
		ItemStack doomed = Quiver.create();
		QuiverInventory doomedInventory = new QuiverInventory(doomed);
		doomedInventory.setItem(0, fletcherArrow.copyWithCount(5));
		ItemEntity doomedEntity = new ItemEntity(level, 0.5D, 128.0D, 0.5D, doomed);
		level.addFreshEntity(doomedEntity);
		boolean killed = doomedEntity.hurtServer(level, level.damageSources().lava(), 10.0F);
		boolean destructed = killed && doomedEntity.isRemoved()
			&& Quiver.contents(doomedEntity.getItem()).stream().allMatch(ItemStack::isEmpty);

		ItemStack doomedSecond = Quiver.create();
		new QuiverInventory(doomedSecond).setItem(0, fletcherArrow.copyWithCount(5));
		List<ItemStack> dropped = Quiver.takeContents(doomedSecond);
		List<ItemStack> droppedAgain = Quiver.takeContents(doomedSecond);
		boolean destruction = destructed && dropped.size() == 1
			&& dropped.get(0).getCount() == 5
			&& dropped.get(0).is(Items.ARROW)
			&& droppedAgain.isEmpty()
			&& Quiver.contents(doomedSecond).stream().allMatch(ItemStack::isEmpty);

		// закрытие схлопывает одинаковые стрелы; активный слот переезжает вместе со стопкой
		ItemStack merging = Quiver.create();
		QuiverInventory mergeInventory = new QuiverInventory(merging);
		mergeInventory.setItem(0, fletcherArrow.copyWithCount(20));
		mergeInventory.setItem(1, fletcherArrow.copyWithCount(30));
		mergeInventory.setItem(2, fletcherArrow.copyWithCount(40));
		mergeInventory.setActive(1);
		mergeInventory.compact();
		var merged = Quiver.contents(merging);
		boolean compacted = merged.get(0).getCount() == 64
			&& merged.get(1).isEmpty()
			&& merged.get(2).getCount() == 26
			&& Quiver.active(merging) == 0;

		// имя/лор: активный слот и количество видны в тултипе
		ItemStack labeled = Quiver.create();
		QuiverInventory labeledInventory = new QuiverInventory(labeled);
		labeledInventory.setItem(2, fletcherArrow.copyWithCount(7));
		labeledInventory.setActive(2);
		ItemLore quiverLore = labeled.get(DataComponents.LORE);
		boolean loreSlot = quiverLore != null
			&& quiverLore.lines().getFirst().getString().contains("слот 3")
			&& quiverLore.lines().getFirst().getString().contains("×7");

		boolean ok = created && persisted && arrowsOnly && bundleStoreBlocked && selected && picked && returned
			&& shiftOut && dragIn && swapIn && dragJunk
			&& quiverProjectile && consumed && noConsume && fallbackLoose && hotbarOnly && releaseConsumed
			&& crossbowOk && multishotOk && destruction && compacted && loreSlot;
		LOGGER.info("Fletcher: колчан — создание {}, содержимое {}, только стрелы {}, мешок не хранит {}, "
				+ "ПКМ {}, ЛКМ {}, shift {}, драг {}, SWAP {}, мусор {}, стрела из колчана {}, расход {}, "
				+ "креатив {}, пустой слот {}, только хотбар {}, выстрел {}, арбалет {}, мультивыстрел {}, "
				+ "уничтожение {}, схлопывание {}, лор {}",
			ok(created), ok(persisted), ok(arrowsOnly), ok(bundleStoreBlocked),
			ok(selected), ok(picked && returned), ok(shiftOut), ok(dragIn), ok(swapIn), ok(dragJunk),
			ok(quiverProjectile), ok(consumed), ok(noConsume), ok(fallbackLoose),
			ok(hotbarOnly), ok(releaseConsumed), ok(crossbowOk), ok(multishotOk), ok(destruction),
			ok(compacted), ok(loreSlot));
		return ok;
	}

	/** Стрелы в инвентаре игрока (колчан сюда не входит). */
	private static int countArrows(Player player) {
		int count = 0;
		for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (stack.is(Items.ARROW)) {
				count += stack.getCount();
			}
		}
		return count;
	}

	/** Свинья-мишень в воздухе: по ней и проверяем попадание. */
	private static Pig pig(ServerLevel level, List<Entity> spawned) {
		Pig pig = EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND);
		pig.setPos(0.5D, 128.0D, 0.5D);
		level.addFreshEntity(pig);
		spawned.add(pig);
		return pig;
	}

	private static void hit(Arrow arrow, LivingEntity target) throws ReflectiveOperationException {
		Method onHit = AbstractArrow.class.getDeclaredMethod("onHitEntity", EntityHitResult.class);
		onHit.setAccessible(true);
		onHit.invoke(arrow, new EntityHitResult(target));
	}

	private static void hitBlock(Arrow arrow, BlockHitResult hit) throws ReflectiveOperationException {
		Method onHit = AbstractArrow.class.getDeclaredMethod("onHitBlock", BlockHitResult.class);
		onHit.setAccessible(true);
		onHit.invoke(arrow, hit);
	}

	private static boolean inGround(AbstractArrow arrow) throws ReflectiveOperationException {
		Method method = AbstractArrow.class.getDeclaredMethod("isInGround");
		method.setAccessible(true);
		return (boolean) method.invoke(arrow);
	}

	private static float waterInertia(AbstractArrow arrow) throws ReflectiveOperationException {
		Method method = AbstractArrow.class.getDeclaredMethod("getWaterInertia");
		method.setAccessible(true);
		return (float) method.invoke(arrow);
	}

	private static float drag(AbstractArrow arrow) throws ReflectiveOperationException {
		Method method = AbstractArrow.class.getDeclaredMethod("getAirDrag");
		method.setAccessible(true);
		return (float) method.invoke(arrow);
	}

	private static double damage(AbstractArrow arrow) throws ReflectiveOperationException {
		Field field = AbstractArrow.class.getDeclaredField("baseDamage");
		field.setAccessible(true);
		return field.getDouble(arrow);
	}

	private static String ok(boolean value) {
		return value ? "OK" : "ПРОВАЛ";
	}
}
