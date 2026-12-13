package gulliver.client;

import gulliver.Gulliver;
import gulliver.api.IResizeableEntity;
import gulliver.debug.SelfTest;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.MixinEnvironment;

import java.util.ArrayList;
import java.util.List;

/**
 * Client half of the -Dgulliver.selftest run (see SelfTest). Once in a
 * world: applies every client mixin, shrinks and grows the local player
 * through the integrated server, lets a few frames render at each size
 * and in third person, then quits the game.
 */
public final class ClientSelfTest {
    private ClientSelfTest() {}

    private static int ticksInWorld;
    private static boolean worldOpened;
    private static final List<String> FAILURES = new ArrayList<>();

    private static int ticksTotal;
    private static volatile boolean finished;

    /**
     * Hard stop for the self-test client: whatever screen it gets stuck on
     * (a loader warning, a confirmation dialog), the process ends after
     * three minutes instead of leaving a window open.
     */
    public static void startWatchdog() {
        if (!SelfTest.ENABLED) return;
        Thread t = new Thread(() -> {
            try {
                // A showcase tour runs much longer than the checks (and slowly on a software renderer).
                boolean tour = java.nio.file.Files.exists(java.nio.file.Path.of("gulliver-showcase-issues"))
                        || java.nio.file.Files.exists(java.nio.file.Path.of("gulliver-showcase-fixes"))
                        || java.nio.file.Files.exists(java.nio.file.Path.of("gulliver-showcase-blocks"))
                        || java.nio.file.Files.exists(java.nio.file.Path.of("gulliver-showcase-new"));
                Thread.sleep(tour ? 1_800_000L : 180_000L);
            } catch (InterruptedException e) {
                return;
            }
            if (!finished) {
                Gulliver.LOGGER.error("GULLIVER SELFTEST CLIENT FAIL [watchdog: no result after 180s]");
                Runtime.getRuntime().halt(1);
            }
        }, "gulliver-selftest-watchdog");
        t.setDaemon(true);
        t.start();
    }
    private static double grappleStartY;
    private static double grapplePeakY;

    /**
     * Server side: shrink the player to 0.125, hand them a fishing rod,
     * build a stone pillar next to them and throw a bobber at its upper
     * side — it should bite into the pillar and stay there.
     */
    private static void setUpGrapple(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        if (server == null) return;
        java.util.UUID id = mc.player.getUUID();
        server.execute(() -> {
            var sp = server.getPlayerList().getPlayer(id);
            if (sp == null) return;
            ((gulliver.api.IResizeableLiving) sp).setBaseSize(0.125F);
            sp.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND,
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.FISHING_ROD));
            var level = (net.minecraft.server.level.ServerLevel) sp.level();
            net.minecraft.core.BlockPos base = sp.blockPosition().east(2);
            for (int dy = 0; dy < 5; dy++) {
                level.setBlockAndUpdate(base.above(dy), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            }
            var hook = new net.minecraft.world.entity.projectile.FishingHook(sp, level, 0, 0);
            hook.setPos(base.getX() - 0.4D, sp.getY() + 3.5D, base.getZ() + 0.5D);
            hook.setDeltaMovement(0.4D, 0.0D, 0.0D);
            level.addFreshEntity(hook);
        });
    }

    private static GulliverConfigScreen configScreen;

    /**
     * Set by the loader's client entrypoint in self-test runs: builds the
     * settings screen the way Mod Menu / the mod list's Config button does.
     */
    public static java.util.function.UnaryOperator<net.minecraft.client.gui.screens.Screen> loaderConfigScreen;

    public static void tick(Minecraft mc) {
        if (!SelfTest.ENABLED) return;
        // Never leave a window hanging: bail out if we don't reach a world
        // (a stray confirmation screen, a failed quick-play, ...).
        if (++ticksTotal > 1600 && ticksInWorld < 430) {
            finished = true;
            Gulliver.LOGGER.error("GULLIVER SELFTEST CLIENT FAIL [stuck on {}]",
                    mc.gui.screen() == null ? "no screen" : mc.gui.screen().getClass().getName());
            mc.stop();
            return;
        }
        //#if MC < 1.21.10
        //$$ // Forge 1.21.1 opens a quick-play world before its event bus starts (no commands, no loot modifiers):
        //$$ // its run has no quick play and the world is opened from the title screen, as a player does.
        //$$ if (mc.player == null && !worldOpened && Boolean.getBoolean("gulliver.selftest.openWorld")
        //$$         && mc.screen instanceof net.minecraft.client.gui.screens.TitleScreen) {
        //$$     worldOpened = true;
        //#if MC >= 1.20.5
        //$$     mc.createWorldOpenFlows().openWorld("selftest", () -> { });
        //#endif
        //$$ }
        //#endif
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) return;
        // Tours film a world already set up: no starter size picker in the way.
        if ((ClientShowcaseFilm.active(mc) || ClientShowcaseIssues.active(mc) || ClientShowcase.active(mc))
                && !ClientShowcaseFilm.pickerScene()) {
            StarterSizeClient.dismiss();
        }
        // With a "gulliver-showcase-fixes" or "-blocks" file: a tour for filming (ClientShowcaseFilm).
        if (ClientShowcaseFilm.active(mc)) {
            ticksTotal = 0;
            if (ClientShowcaseFilm.tick(mc)) {
                finished = true;
                mc.stop();
            }
            return;
        }
        // With a "gulliver-showcase-issues" file: the tour of the issue fixes instead.
        if (ClientShowcaseIssues.active(mc)) {
            ticksTotal = 0;
            if (ClientShowcaseIssues.tick(mc)) {
                finished = true;
                mc.stop();
            }
            return;
        }
        // With a "gulliver-showcase" file in the run folder: the scripted tour instead of the checks.
        if (ClientShowcase.active(mc)) {
            ticksTotal = 0;
            if (ClientShowcase.tick(mc)) {
                finished = true;
                mc.stop();
            }
            return;
        }
        // A client catching up runs several ticks in one frame: give the server up to 5 s of real time for the click.
        if (ticksInWorld == 208 && !p.getMainHandItem().isEmpty()
                && System.nanoTime() - foxClickNanos < 5_000_000_000L) return;
        if (ticksInWorld == 215 && !gulliver.common.ShoulderHelper.handOccupied(p)
                && System.nanoTime() - foxClickNanos < 5_000_000_000L) return;
        ticksInWorld++;
        if (ticksInWorld > 262 && ticksInWorld < 285) grapplePeakY = Math.max(grapplePeakY, p.getY());
        // Opt-in: a "selftest-screenshots" file in the run folder saves each settings tab.
        if (ticksInWorld >= 303 && ticksInWorld <= 315 && (ticksInWorld - 303) % 4 == 0) screenshot(mc);
        switch (ticksInWorld) {
            // Starter size picker (#32): opens for a player who hasn't picked; picking Giant makes the player size 8.
            case 20 -> {
                // A world from an earlier run already knows this player's pick: forget it, which asks again.
                var server = mc.getSingleplayerServer();
                java.util.UUID id = p.getUUID();
                if (server != null) server.execute(() -> {
                    var sp = server.getPlayerList().getPlayer(id);
                    if (sp != null && gulliver.common.StarterSizes.hasChosen(sp)) {
                        gulliver.common.StarterSizes.reset(server, sp);
                    }
                });
            }
            // With screenshots on: the stage at Tiny and at Normal too (it glides for half a second).
            case 52 -> {
                if (mc.gui.screen() instanceof StarterSizeScreen picker) picker.pick(0);
            }
            case 64, 78 -> screenshot(mc);
            case 66 -> {
                if (mc.gui.screen() instanceof StarterSizeScreen picker) picker.pick(1);
            }
            case 80 -> {
                boolean open = mc.gui.screen() instanceof StarterSizeScreen;
                check(open, "the starter size picker opens on the first join (screen: "
                        + (mc.gui.screen() == null ? "none" : mc.gui.screen().getClass().getSimpleName()) + ")");
                if (open) {
                    StarterSizeScreen picker = (StarterSizeScreen) mc.gui.screen();
                    check(picker.optionCount() == 3, "the picker offers Tiny, Normal and Giant");
                    picker.pick(2);
                }
            }
            case 92 -> {
                screenshot(mc); // the picker with Giant picked, when screenshots are on
                if (mc.gui.screen() instanceof StarterSizeScreen picker) picker.pressStart();
            }
            case 99 -> {
                check(mc.gui.screen() == null, "the picker closes on Start");
                check(Math.abs(((IResizeableEntity) p).getSizeMultiplier() - 8.0F) < 1.0E-3F,
                        "picking Giant makes the player size 8 (got " + ((IResizeableEntity) p).getSizeMultiplier() + ")");
            }
            case 100 -> {
                try {
                    MixinEnvironment.getCurrentEnvironment().audit();
                    Gulliver.LOGGER.info("selftest ok   client mixin audit");
                } catch (Throwable t) {
                    FAILURES.add("client mixin audit: " + t);
                    Gulliver.LOGGER.error("client mixin audit failed", t);
                }
                resizeOnServer(mc, 0.25F);
            }
            case 140 -> {
                check(Math.abs(((IResizeableEntity) p).getSizeMultiplier() - 0.25F) < 1.0E-3F,
                        "local player shrank to 0.25 (got " + ((IResizeableEntity) p).getSizeMultiplier() + ")");
                check(Math.abs(p.getBbHeight() - 1.8F * 0.25F) < 0.05F, "local player hitbox shrank");
                mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
            }
            case 180 -> resizeOnServer(mc, 4.0F);
            // A normal fox in short grass, seen from above by a 4x player: sneak + use picks it up past the grass.
            case 192 -> setUpFoxInGrass(mc);
            case 203 -> {
                mc.options.keyShift.setDown(true);
                aimAtFox(mc);
                freeHand(mc);
            }
            case 209 -> {
                check(mc.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                                && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK
                                && mc.level.getBlockState(hit.getBlockPos()).is(shortGrass()),
                        "the crosshair is on the short grass the fox stands in");
                var behind = gulliver.common.ShoulderHelper.carryableBehindPlant(p, mc.hitResult, PickBoost::clickRadius);
                check(behind != null, "the fox is found behind the grass it stands in");
                if (behind == null) explainFox(mc);
                net.minecraft.client.KeyMapping.click(mc.options.keyUse.getDefaultKey());
                foxClickNanos = System.nanoTime();
            }
            case 216 -> {
                check(gulliver.common.ShoulderHelper.handOccupied(p),
                        "sneak + use on short grass picks up the fox standing in it (after "
                                + (System.nanoTime() - foxClickNanos) / 1_000_000L + " ms)");
                if (!gulliver.common.ShoulderHelper.handOccupied(p)) explainFox(mc);
                mc.options.keyShift.setDown(false);
                clearFox(mc);
            }
            case 220 -> {
                check(Math.abs(((IResizeableEntity) p).getSizeMultiplier() - 4.0F) < 1.0E-3F,
                        "local player grew to 4 (got " + ((IResizeableEntity) p).getSizeMultiplier() + ")");
                mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
                resizeOnServer(mc, 1.0F);
            }
            case 240 -> setUpGrapple(mc);
            case 262 -> {
                var server = mc.getSingleplayerServer();
                if (server != null) server.execute(() -> {
                    var sp = server.getPlayerList().getPlayer(p.getUUID());
                    boolean anchored = sp != null && sp.fishing != null
                            && sp.fishing.getDeltaMovement().lengthSqr() < 1.0E-6D;
                    gulliver.Gulliver.LOGGER.info("selftest {} grapple hook anchored on the wall", anchored ? "ok  " : "FAIL");
                    if (!anchored) FAILURES.add("grapple hook anchored");
                    if (sp != null && sp.fishing != null) sp.fishing.retrieve(sp.getMainHandItem());
                });
                grappleStartY = p.getY();
                grapplePeakY = p.getY();
            }
            case 285 -> {
                double rise = grapplePeakY - grappleStartY;
                check(rise > 1.0D, "reeling in an anchored hook pulls the tiny up (rose " + rise + ")");
                resizeOnServer(mc, 1.0F);
            }
            case 296 -> {
                if (loaderConfigScreen != null) {
                    net.minecraft.client.gui.screens.Screen s = null;
                    try {
                        s = loaderConfigScreen.apply(null);
                    } catch (Throwable t) {
                        Gulliver.LOGGER.error("loader config button failed", t);
                    }
                    check(s instanceof GulliverConfigScreen, "the loader's config button builds the settings screen");
                } else {
                    Gulliver.LOGGER.info("selftest skip loader config button (Mod Menu not installed)");
                }
            }
            // Config screen: open it, render every tab, save a change through Done.
            case 300 -> {
                configScreen = new GulliverConfigScreen(null);
                mc.gui.setScreen(configScreen);
            }
            case 304 -> {
                check(mc.gui.screen() == configScreen, "config screen opens");
                configScreen.showPage(1);
            }
            case 308 -> configScreen.showPage(2);
            case 312 -> configScreen.showPage(3);
            case 316 -> {
                configScreen.draft().general.trampleSizeRatio = 0.35D;
                configScreen.pressDone();
            }
            case 320 -> {
                check(mc.gui.screen() == null, "config screen closes on Done");
                check(gulliver.common.GulliverConfig.INSTANCE.general.trampleSizeRatio == 0.35D,
                        "Done applies the edited settings");
                gulliver.common.GulliverConfig.INSTANCE.general.trampleSizeRatio = 0.4D;
                gulliver.common.GulliverConfig.save();
            }
            // Re-picking (#32): with the config option and the game rule on, /gulliver starter opens the
            // picker again to change the size; with the rule off it doesn't.
            case 330 -> {
                gulliver.common.GulliverConfig.INSTANCE.starterSize.allowRepick = true;
                repickRule(mc, true);
            }
            case 336 -> p.connection.sendCommand("gulliver starter");
            case 366 -> screenshot(mc); // the picker in change-your-size mode, when screenshots are on
            case 370 -> {
                boolean open = mc.gui.screen() instanceof StarterSizeScreen s && s.repick();
                check(open, "/gulliver starter opens the picker again to change the size (config and rule on)");
                if (mc.gui.screen() instanceof StarterSizeScreen picker) {
                    picker.pick(2);
                    picker.pressStart();
                }
            }
            case 385 -> {
                check(Math.abs(((IResizeableEntity) p).getSizeMultiplier() - 8.0F) < 1.0E-3F,
                        "changing the starter size to Giant makes the player size 8 (got "
                                + ((IResizeableEntity) p).getSizeMultiplier() + ")");
                repickRule(mc, false);
            }
            case 390 -> p.connection.sendCommand("gulliver starter");
            case 420 -> {
                check(!(mc.gui.screen() instanceof StarterSizeScreen),
                        "with the game rule off, /gulliver starter doesn't open the picker again");
                gulliver.common.GulliverConfig.INSTANCE.starterSize.allowRepick = false;
                repickRule(mc, true);
                resizeOnServer(mc, 1.0F);
            }
            case 430 -> {
                finished = true;
                if (FAILURES.isEmpty()) Gulliver.LOGGER.info("GULLIVER SELFTEST CLIENT PASS");
                else Gulliver.LOGGER.error("GULLIVER SELFTEST CLIENT FAIL {}", FAILURES);
                mc.stop();
            }
            default -> { }
        }
    }

    private static net.minecraft.core.BlockPos foxCell;
    private static long foxClickNanos;

    private static net.minecraft.world.level.block.Block shortGrass() {
        //#if MC >= 1.20.3
        return net.minecraft.world.level.block.Blocks.SHORT_GRASS;
        //#else
        //$$ return net.minecraft.world.level.block.Blocks.GRASS;
        //#endif
    }

    private static void setUpFoxInGrass(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        if (server == null) return;
        java.util.UUID id = mc.player.getUUID();
        net.minecraft.core.BlockPos cell = mc.player.blockPosition().east(3);
        foxCell = cell;
        server.execute(() -> {
            var sp = server.getPlayerList().getPlayer(id);
            if (sp == null) return;
            sp.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.ItemStack.EMPTY);
            var level = (net.minecraft.server.level.ServerLevel) sp.level();
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) for (int dy = 0; dy < 9; dy++) {
                level.setBlockAndUpdate(cell.offset(dx, dy, dz), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
            }
            level.setBlockAndUpdate(cell.below(), net.minecraft.world.level.block.Blocks.GRASS_BLOCK.defaultBlockState());
            level.setBlockAndUpdate(cell, shortGrass().defaultBlockState());
            SelfTest.runCommand(level, "summon minecraft:fox " + (cell.getX() + 0.5D) + " " + cell.getY() + " "
                    + (cell.getZ() + 0.5D) + " {NoAI:1b,Silent:1b}");
        });
    }

    /** Growing to 4x bursts blocks, and a dirt block picked up from them fills the hand: no pick-up then. */
    private static void freeHand(Minecraft mc) {
        foxClickNanos = System.nanoTime();
        var server = mc.getSingleplayerServer();
        if (server == null) return;
        server.execute(() -> {
            SelfTest.runCommand(server.overworld(), "kill @e[type=minecraft:item]");
            SelfTest.runCommand(server.overworld(), "clear @a");
        });
    }

    private static void aimAtFox(Minecraft mc) {
        LocalPlayer p = mc.player;
        // The middle of the grass's top face: the click's ray meets the outline there, and the fox just below it.
        var grass = mc.level.getBlockState(foxCell).getShape(mc.level, foxCell);
        if (grass.isEmpty()) return;
        var top = grass.bounds().move(foxCell);
        var to = new net.minecraft.world.phys.Vec3((top.minX + top.maxX) / 2.0D, top.maxY, (top.minZ + top.maxZ) / 2.0D)
                .subtract(p.getEyePosition());
        p.setYRot((float) Math.toDegrees(Math.atan2(-to.x, to.z)));
        p.setXRot((float) -Math.toDegrees(Math.atan2(to.y, Math.sqrt(to.x * to.x + to.z * to.z))));
    }

    /** What both sides see when the fox wasn't picked up. */
    private static void explainFox(Minecraft mc) {
        LocalPlayer p = mc.player;
        var near = new net.minecraft.world.phys.AABB(foxCell).inflate(4.0D);
        Gulliver.LOGGER.info("selftest fox client: screen {} aimed {} at {} behind {} sneak {} hand {} pos {} look {}/{} near {}",
                mc.gui.screen(), mc.hitResult == null ? null : mc.hitResult.getType(),
                mc.hitResult == null ? null : mc.hitResult.getLocation(),
                gulliver.common.ShoulderHelper.carryableBehindPlant(p, mc.hitResult, PickBoost::clickRadius),
                p.isShiftKeyDown(), p.getMainHandItem(), p.position(), p.getYRot(), p.getXRot(), p.level().getEntities(p, near));
        var server = mc.getSingleplayerServer();
        if (server == null) return;
        java.util.UUID id = p.getUUID();
        server.execute(() -> {
            var sp = server.getPlayerList().getPlayer(id);
            if (sp == null) return;
            for (var e : sp.level().getEntities(sp, near)) {
                Gulliver.LOGGER.info("selftest fox server: {} box {} carryable {} sneak {} hand {} pos {}", e, e.getBoundingBox(),
                        gulliver.common.ShoulderHelper.canCarry(sp, e), sp.isShiftKeyDown(), sp.getMainHandItem(), sp.position());
            }
        });
    }

    private static void clearFox(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        if (server == null) return;
        java.util.UUID id = mc.player.getUUID();
        server.execute(() -> {
            var sp = server.getPlayerList().getPlayer(id);
            if (sp == null) return;
            gulliver.common.ShoulderHelper.drop(sp);
            SelfTest.runCommand((net.minecraft.server.level.ServerLevel) sp.level(), "kill @e[type=minecraft:fox]");
        });
    }

    private static void screenshot(Minecraft mc) {
        //#if MC >= 26.2
        if (java.nio.file.Files.exists(mc.gameDirectory.toPath().resolve("selftest-screenshots"))) {
            net.minecraft.client.Screenshot.grab(mc.gameDirectory, mc.gameRenderer.mainRenderTarget(), msg -> { });
        }
        //#endif
    }

    /** Resize the local player's server-side twin; the size packet brings it back. */
    private static void resizeOnServer(Minecraft mc, float size) {
        var server = mc.getSingleplayerServer();
        if (server == null) {
            FAILURES.add("no integrated server");
            return;
        }
        java.util.UUID id = mc.player.getUUID();
        server.execute(() -> {
            var sp = server.getPlayerList().getPlayer(id);
            if (sp != null) ((gulliver.api.IResizeableLiving) sp).setBaseSize(size);
        });
    }

    /** Sets the starter re-pick game rule on the integrated server. */
    private static void repickRule(Minecraft mc, boolean on) {
        var server = mc.getSingleplayerServer();
        if (server == null) return;
        server.execute(() -> {
            //#if MC >= 1.21.11
            String rule = "gulliver:starter_repick";
            //#else
            //$$ String rule = "gulliverStarterRepick";
            //#endif
            SelfTest.runCommand(server.overworld(), "gamerule " + rule + " " + on);
        });
    }

    private static void check(boolean ok, String what) {
        if (!ok) FAILURES.add(what);
        Gulliver.LOGGER.info("selftest {} {}", ok ? "ok  " : "FAIL", what);
    }
}
