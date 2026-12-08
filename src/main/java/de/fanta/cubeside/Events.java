package de.fanta.cubeside;

import com.mojang.realmsclient.client.RealmsClient;
import com.mojang.realmsclient.dto.RealmsServer;
import com.mojang.realmsclient.dto.RealmsServerList;
import de.fanta.cubeside.config.Configs;
import de.fanta.cubeside.data.ChatDatabase;
import de.fanta.cubeside.util.ChatHudMethods;
import de.fanta.cubeside.util.ChatUtils;
import de.fanta.cubeside.util.SoundThread;
import de.iani.cubesideutils.fabric.permission.PermissionHandler;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.BlockTransformer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockTransformers;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import org.apache.logging.log4j.Level;

public class Events {

    private boolean flyingLastTick = false;
    private CameraType lastmode = CameraType.FIRST_PERSON;
    private SoundEvent sound;

    private SoundThread soundThread;

    private boolean connect;

    private LocalDate lastTickDate;

    public Events() {
    }

    public void init() {
        ClientPlayConnectionEvents.INIT.register((handler, client) -> {
            ((ChatHudMethods) client.gui.hud.getChat()).cubesideMod$resetDuplicateMessageState();
            if (Configs.Chat.SaveMessagesToDatabase.getBooleanValue() && !CubesideClientFabric.databaseinuse) {
                if (!connect) {
                    String worldName;
                    if (client.hasSingleplayerServer()) {
                        worldName = getMapName(client);
                    } else {
                        worldName = getServerName(handler);
                    }

                    if (worldName == null) {
                        CubesideClientFabric.LOGGER.log(Level.WARN, "WorldName is Null :(");
                        return;
                    }
                    if (worldName.endsWith(":25565")) {
                        int portSepLoc = worldName.lastIndexOf(':');
                        if (portSepLoc != -1) {
                            worldName = worldName.substring(0, portSepLoc);
                        }
                    }

                    String finalWorldName = scrubNameFile(worldName);
                    connect = true;
                    CubesideClientFabric.setLoadingMessages(true);

                    try {
                        CubesideClientFabric.setChatDatabase(new ChatDatabase(finalWorldName, handler.registryAccess()));

                        List<Component> messages = CubesideClientFabric.getChatDatabase().loadMessages(Configs.Chat.ChatMessageLimit.getIntegerValue());
                        List<String> commands = CubesideClientFabric.getChatDatabase().loadCommands();

                        client.gui.hud.getChat().clearMessages(true);
                        if (messages != null) {
                            messages.forEach(((ChatHudMethods) client.gui.hud.getChat())::cubesideMod$addStoredChatMessage);
                        }
                        if (commands != null) {
                            commands.forEach(((ChatHudMethods) client.gui.hud.getChat())::cubesideMod$addStoredCommand);
                        }
                    } finally {
                        CubesideClientFabric.setLoadingMessages(false);

                        CubesideClientFabric.messageQueue.forEach(text -> client.gui.hud.getChat().addServerSystemMessage(text));
                        CubesideClientFabric.messageQueue.clear();

                    }

                }
            }
        });

        ClientPlayConnectionEvents.DISCONNECT.register((_, _) -> {
            ChatDatabase chatDatabase = CubesideClientFabric.getChatDatabase();
            if (chatDatabase != null) {
                chatDatabase.close();
                CubesideClientFabric.setChatDatabase(null);
            }

            if (Configs.Chat.SaveMessagesToDatabase.getBooleanValue()) {
                connect = false;
            }
            CubesideClientFabric.setChatInfo(null);
        });

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.player != null) {
                if (Configs.Generic.ThirdPersonElytra.getBooleanValue()) {
                    if (mc.player.isFallFlying()) {
                        if (!flyingLastTick) {
                            flyingLastTick = true;
                            lastmode = mc.options.getCameraType();
                            mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                        }
                    } else {
                        if (flyingLastTick) {
                            flyingLastTick = false;
                            mc.options.setCameraType(lastmode);
                        }
                    }
                }

                if (Configs.Generic.ElytraAlarm.getBooleanValue()) {
                    if (sound == null) {
                        Identifier location = Identifier.fromNamespaceAndPath(CubesideClientFabric.MODID, "alarm");
                        sound = SoundEvent.createVariableRangeEvent(location);
                    }
                    if (mc.player.isFallFlying() && mc.player.getY() <= mc.level.getMinY()) {
                        if (soundThread == null) {
                            soundThread = SoundThread.of(1944, sound, mc.player);
                            soundThread.start();
                        }
                    } else if (soundThread != null && soundThread.isRunning()) {
                        soundThread.stopThread();
                        soundThread = null;
                    }
                }

                while (KeyBinds.AUTO_CHAT.consumeClick()) {
                    if (PermissionHandler.hasPermission("cubeside.autochat")) {
                        if (Configs.PermissionSettings.AutoChat.getBooleanValue()) {
                            Configs.PermissionSettings.AutoChat.setBooleanValue(false);
                            Minecraft.getInstance().gui.chatListener().handleSystemMessage(Component.nullToEmpty("§cAuto Chat deaktiviert"), true);
                        } else {
                            Configs.PermissionSettings.AutoChat.setBooleanValue(true);
                            Minecraft.getInstance().gui.chatListener().handleSystemMessage(Component.nullToEmpty("§aAuto Chat aktiviert"), true);
                        }
                        Configs.saveToFile();
                    } else {
                        ChatUtils.sendErrorMessage("AutoChat kannst du erst ab Staff benutzen!");
                    }
                }

                while (KeyBinds.TOGGLE_SHOW_ENTITIES_IN_SPECTATOR_MODE.consumeClick()) {
                    if (Configs.Generic.ShowInvisibleEntitiesInSpectator.getBooleanValue()) {
                        Configs.Generic.ShowInvisibleEntitiesInSpectator.setBooleanValue(false);
                        Minecraft.getInstance().gui.chatListener().handleSystemMessage(Component.nullToEmpty("§aUnsichtbare Entities werden jetzt im Spectator nicht mehr angezeigt!"), true);
                    } else {
                        Configs.Generic.ShowInvisibleEntitiesInSpectator.setBooleanValue(true);
                        Minecraft.getInstance().gui.chatListener().handleSystemMessage(Component.nullToEmpty("§aUnsichtbare Entities werden jetzt im Spectator wieder angezeigt!"), true);
                    }
                    Configs.saveToFile();
                }

                while (KeyBinds.SET_MINING_ASSISTANT_START_POINT.consumeClick()) {
                    MiningAssistent.setStartPos(Minecraft.getInstance().player.blockPosition());
                    Minecraft.getInstance().gui.chatListener().handleSystemMessage(Component.nullToEmpty("MiningAssistent start position set"), true);
                }

                while (KeyBinds.TOGGLE_MINING_ASSISTANT.consumeClick()) {
                    Configs.MiningAssistent.MiningAssistentEnabled.setBooleanValue(!Configs.MiningAssistent.MiningAssistentEnabled.getBooleanValue());
                    Configs.saveToFile();
                    Minecraft.getInstance().gui.chatListener().handleSystemMessage(Component.nullToEmpty("MiningAssistent set to: " + (Configs.MiningAssistent.MiningAssistentEnabled.getBooleanValue() ? "§atrue" : "§cfalse")), true);
                }

                while (KeyBinds.WOOD_STRIPING.consumeClick()) {
                    Configs.Generic.WoodStriping.setBooleanValue(!Configs.Generic.WoodStriping.getBooleanValue());
                    Configs.saveToFile();
                    Minecraft.getInstance().gui.chatListener().handleSystemMessage(Component.nullToEmpty("WoodStriping set to: " + (Configs.Generic.WoodStriping.getBooleanValue() ? "§atrue" : "§cfalse")), true);
                }

                while (KeyBinds.CREATE_GRASS_PATH.consumeClick()) {
                    Configs.Generic.CreateGrassPath.setBooleanValue(!Configs.Generic.CreateGrassPath.getBooleanValue());
                    Configs.saveToFile();
                    Minecraft.getInstance().gui.chatListener().handleSystemMessage(Component.nullToEmpty("CreateGrassPath set to: " + (Configs.Generic.CreateGrassPath.getBooleanValue() ? "§atrue" : "§cfalse")), true);
                }

                while (KeyBinds.EDIT_SIGN.consumeClick()) {
                    Configs.Generic.SignEdit.setBooleanValue(!Configs.Generic.SignEdit.getBooleanValue());
                    Configs.saveToFile();
                    Minecraft.getInstance().gui.chatListener().handleSystemMessage(Component.nullToEmpty("SignEdit set to: " + (Configs.Generic.SignEdit.getBooleanValue() ? "§atrue" : "§cfalse")), true);
                }
            }

            if (Configs.Chat.SaveMessagesToDatabase.getBooleanValue()) {
                LocalDate date = LocalDate.now();
                if (lastTickDate != null) {
                    if (!lastTickDate.isEqual(date)) {
                        ChatUtils.sendNormalMessage("Neuer Tag: " + date.format(DateTimeFormatter.ofPattern("dd.MM.yyyy")));
                    }
                }
                lastTickDate = date;
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, _) -> {
            CubesideClientFabric.commands.register(dispatcher);
        });

        // Font measurements can upload glyphs, so collect text before GPU render passes begin.
        LevelRenderEvents.COLLECT_SUBMITS.register(context -> MiningAssistent.render(context.poseStack(), context.submitNodeCollector()));

        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            ItemStack itemInHand = player.getItemInHand(hand);
            BlockPos blockPos = hitResult.getBlockPos();
            BlockState blockState = world.getBlockState(blockPos);

            if (!Configs.Generic.WoodStriping.getBooleanValue() && canTransformBlock(itemInHand, BlockTransformers.AXE, SoundEvents.AXE_STRIP, world, blockPos, hitResult.getDirection())) {
                return InteractionResult.FAIL;
            }

            if (!Configs.Generic.CreateGrassPath.getBooleanValue() && canTransformBlock(itemInHand, BlockTransformers.SHOVEL, SoundEvents.SHOVEL_FLATTEN, world, blockPos, hitResult.getDirection())) {
                return InteractionResult.FAIL;
            }

            if (!Configs.Generic.SignEdit.getBooleanValue() && blockState.getBlock() instanceof SignBlock) {
                return InteractionResult.FAIL;
            }

            return InteractionResult.PASS;
        });
    }

    private static boolean canTransformBlock(ItemStack item, ResourceKey<BlockTransformer> key, Holder<SoundEvent> sound, net.minecraft.world.level.Level world, BlockPos pos, Direction face) {
        Holder<BlockTransformer> transformer = item.get(DataComponents.BLOCK_TRANSFORMER);
        if (transformer == null || !transformer.is(key)) {
            return false;
        }
        return transformer.value().transforms().stream()
                .filter(transform -> transform.sound().filter(sound::equals).isPresent() && !transform.disallowedFaces().contains(face))
                .anyMatch(transform -> transform.blockStateProvider().value().getOptionalState(world, world.getRandom(), pos) != null);
    }

    public String getMapName(Minecraft client) {
        Optional<IntegratedServer> integratedServer = Optional.ofNullable(client.getSingleplayerServer());

        if (integratedServer.isEmpty()) {
            String error = "Tried fetching map name on a non-integrated server!";
            CubesideClientFabric.LOGGER.fatal(error);
            throw new IllegalStateException(error);
        }

        return integratedServer.get().getWorldPath(LevelResource.ROOT).normalize().toFile().getName();
    }

    public String getServerName(ClientPacketListener networkHandler) {
        String serverName = null;

        try {
            ServerData serverInfo = networkHandler.getServerData();
            serverInfo = serverInfo != null ? serverInfo : Minecraft.getInstance().getCurrentServer();
            boolean isRealm = serverInfo != null && serverInfo.isRealm();
            if (serverInfo != null) {
                boolean isOnLAN = serverInfo.isLan();
                if (isOnLAN) {
                    CubesideClientFabric.LOGGER.warn("LAN server detected!");
                    serverName = serverInfo.name;
                } else if (isRealm) {
                    CubesideClientFabric.LOGGER.info("Server is a Realm.");
                    RealmsClient realmsClient = RealmsClient.getOrCreate(Minecraft.getInstance());
                    RealmsServerList realmsServerList = realmsClient.listRealms();
                    for (RealmsServer realmsServer : realmsServerList.servers()) {
                        if (realmsServer.name.equals(serverInfo.name)) {
                            serverName = "Realm_" + realmsServer.id + "." + realmsServer.ownerUUID;
                            break;
                        }
                    }
                } else {
                    serverName = serverInfo.ip;
                }
            }
        } catch (Exception var6) {
            CubesideClientFabric.LOGGER.error("error getting ServerData", var6);
        }

        return serverName;
    }

    public static String scrubNameFile(String input) {
        if (input == null) {
            return "";
        }

        return input
                .replace("<", "~less~")
                .replace(">", "~greater~")
                .replace(":", "~colon~")
                .replace("\"", "~quote~")
                .replace("/", "~slash~")
                .replace("\\", "~backslash~")
                .replace("|", "~pipe~")
                .replace("?", "~question~")
                .replace("*", "~star~");
    }
}
