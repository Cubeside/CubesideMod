package de.fanta.cubeside.mixin;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import de.fanta.cubeside.ChatInfoHud;
import de.fanta.cubeside.CubesideClientFabric;
import de.fanta.cubeside.chat.DuplicateMessageFormatter;
import de.fanta.cubeside.chat.DuplicateMessageTracker;
import de.fanta.cubeside.config.Configs;
import de.fanta.cubeside.data.ChatDatabase;
import de.fanta.cubeside.util.ChatHudMethods;
import de.fanta.cubeside.util.ChatUtils;
import de.iani.cubesideutils.fabric.permission.PermissionHandler;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.multiplayer.chat.GuiMessageSource;
import net.minecraft.client.multiplayer.chat.GuiMessageTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MessageSignature;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ChatComponent.class)
public abstract class MixinChatHud implements ChatHudMethods {
    @Unique
    private static final Date DATE = new Date();
    @Unique
    private final DuplicateMessageTracker duplicateMessageTracker = new DuplicateMessageTracker();
    @Unique
    private Component pendingOriginalMessage;
    @Unique
    private GuiMessage pendingVisibleMessage;
    @Unique
    private DuplicateMessageTracker.Decision pendingDuplicateDecision;
    @Unique
    private boolean pendingAggregationEnabled;
    @Unique
    private static boolean invalidDuplicateFormatWarningLogged;
    @Unique
    private static ChatInfoHud chatInfoHud;
    @Final
    @Shadow
    private Minecraft minecraft;

    @Unique
    private static String getChatTimestamp() {
        SimpleDateFormat sdf = new SimpleDateFormat("[HH:mm:ss]");
        DATE.setTime(System.currentTimeMillis());
        return sdf.format(DATE);
    }

    @Redirect(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/ChatComponent;logChatMessage(Lnet/minecraft/client/multiplayer/chat/GuiMessage;)V"))
    private void prepareVisibleMessage(ChatComponent instance, GuiMessage message) {
        Component originalMessage = pendingOriginalMessage != null ? pendingOriginalMessage : message.content();
        DuplicateMessageTracker.Key key = new DuplicateMessageTracker.Key(originalMessage.copy(), message.source(), message.tag());
        DuplicateMessageTracker.Decision decision;
        pendingAggregationEnabled = Configs.Chat.CountDuplicateMessages.getBooleanValue();
        if (pendingAggregationEnabled) {
            decision = duplicateMessageTracker.prepareVisible(key, allMessages, trimmedMessages);
        } else {
            duplicateMessageTracker.reset();
            decision = new DuplicateMessageTracker.Decision(key, 1, false, false, 0);
        }

        GuiMessage visibleMessage = decision.duplicate() ? withDuplicateCount(message, decision.count()) : message;
        pendingDuplicateDecision = decision;
        pendingVisibleMessage = visibleMessage;
        logChatMessage(visibleMessage);
    }

    @Shadow
    public abstract void addRecentChat(String message);

    @Shadow
    public abstract void logChatMessage(GuiMessage message);

    @Shadow
    @Final
    public List<GuiMessage.Line> trimmedMessages;

    @Shadow
    @Final
    public List<GuiMessage> allMessages;

    @Invoker("addMessageToDisplayQueue")
    protected abstract void cubesideMod$invokeAddMessageToDisplayQueue(GuiMessage message);

    @Invoker("addMessageToQueue")
    protected abstract void cubesideMod$invokeAddMessageToQueue(GuiMessage message);

    @Shadow
    public abstract void scrollChat(int amount);

    @Inject(method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;ILnet/minecraft/client/gui/components/ChatComponent$DisplayMode;Z)V", at = @At(value = "RETURN"))
    private void renderChatHudInfo(GuiGraphicsExtractor context, Font font, int currentTick, ChatComponent.DisplayMode displayMode, boolean changeCursorOnInsertions, CallbackInfo ci) {
        if (displayMode.foreground) {
            chatInfoHud = chatInfoHud != null ? chatInfoHud : new ChatInfoHud();
            chatInfoHud.onRenderChatInfoHud(context);
        }
    }

    @ModifyVariable(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V", at = @At("HEAD"), argsOnly = true)
    private Component modifyMessages(Component componentIn) {
        if (CubesideClientFabric.isLoadingMessages()) {
            return componentIn;
        }

        Component originalMessage = componentIn;
        if (!Configs.Chat.CountDuplicateMessages.getBooleanValue()) {
            duplicateMessageTracker.reset();
        }

        if (Configs.PermissionSettings.AutoChat.getBooleanValue()) {
            String s = componentIn.toString();
            String[] arr = s.split(" ");

            if (arr.length >= 16) {
                if (arr[7].equals("literal{From") && arr[8].equals("}[style={color=light_purple}],") && (arr[16].contains("style={color=white}") || arr[16].contains("style={color=green}"))) {
                    if (minecraft.player != null) {
                        if (PermissionHandler.hasPermission("cubeside.autochat")) {
                            minecraft.player.connection.sendCommand("r " + Configs.PermissionSettings.AutoChatAntwort.getStringValue());
                        } else {
                            ChatUtils.sendErrorMessage("AutoChat kannst du erst ab Staff benutzen!");
                        }
                    }

                }
            }
        }

        if (Configs.Generic.AFKPling.getBooleanValue()) {
            String AFKMessage = componentIn.getString();
            if (AFKMessage.equals("* Du bist nun abwesend.")) {
                playAFKSound();
            }
        }

        if (Configs.Chat.ChatTimeStamps.getBooleanValue()) {
            MutableComponent component = Component.literal("");
            MutableComponent timestamp = Component.literal(getChatTimestamp() + " ");
            timestamp.setStyle(Style.EMPTY.withColor(Configs.Chat.TimeStampColor.getColor().intValue));
            component.append(timestamp);
            component.append(componentIn);
            componentIn = component;
        }

        pendingOriginalMessage = originalMessage;
        pendingVisibleMessage = null;
        pendingDuplicateDecision = null;
        return componentIn;
    }

    @Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V", at = @At("HEAD"), cancellable = true)
    private void queueMessageWhileLoading(Component message, MessageSignature signature, GuiMessageSource source, GuiMessageTag tag, CallbackInfo ci) {
        if (CubesideClientFabric.isLoadingMessages()) {
            CubesideClientFabric.messageQueue.add(message);
            clearPendingMessage();
            ci.cancel();
        }
    }

    @Redirect(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/ChatComponent;addMessageToDisplayQueue(Lnet/minecraft/client/multiplayer/chat/GuiMessage;)V"))
    private void addPreparedMessageToDisplay(ChatComponent instance, GuiMessage message) {
        GuiMessage visibleMessage = pendingVisibleMessage != null ? pendingVisibleMessage : message;
        cubesideMod$invokeAddMessageToDisplayQueue(visibleMessage);
        if (pendingDuplicateDecision != null && pendingDuplicateDecision.removedLineCount() > 0) {
            scrollChat(-pendingDuplicateDecision.removedLineCount());
        }
    }

    @Redirect(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/ChatComponent;addMessageToQueue(Lnet/minecraft/client/multiplayer/chat/GuiMessage;)V"))
    private void addPreparedMessageToQueue(ChatComponent instance, GuiMessage message) {
        GuiMessage visibleMessage = pendingVisibleMessage != null ? pendingVisibleMessage : message;
        cubesideMod$invokeAddMessageToQueue(visibleMessage);

        DuplicateMessageTracker.Decision decision = pendingDuplicateDecision;
        boolean persistenceSucceeded = persistVisibleMessage(visibleMessage, decision != null && decision.duplicate() && decision.previousPersisted());
        if (pendingAggregationEnabled && decision != null) {
            duplicateMessageTracker.commit(decision, visibleMessage, DuplicateMessageTracker.sequencePersisted(decision, persistenceSucceeded));
        }
        clearPendingMessage();
    }

    @Inject(method = "clearMessages(Z)V", at = @At("HEAD"))
    private void resetDuplicateMessageState(boolean clearHistory, CallbackInfo ci) {
        duplicateMessageTracker.reset();
        clearPendingMessage();
    }

    @Inject(method = "addRecentChat", at = @At("HEAD"))
    private void addMessageHistory(String message, CallbackInfo ci) {
        if (CubesideClientFabric.isLoadingMessages()) {
            return;
        }
        if (Configs.Chat.SaveMessagesToDatabase.getBooleanValue()) {
            ChatDatabase chatDatabase = CubesideClientFabric.getChatDatabase();
            if (chatDatabase != null) {
                try {
                    chatDatabase.addCommandEntry(message);
                } catch (Throwable e) {
                    CubesideClientFabric.LOGGER.log(Level.WARN, "Command can not save to Database " + e.getMessage());
                }
            }
        }
    }

    @Override
    public void cubesideMod$addStoredChatMessage(Component message) {
        GuiMessage storedMessage = new GuiMessage(0, message, null, GuiMessageSource.SYSTEM_SERVER, new GuiMessageTag(10631423, null, Component.literal("*"), null));
        cubesideMod$invokeAddMessageToDisplayQueue(storedMessage);
        cubesideMod$invokeAddMessageToQueue(storedMessage);
    }

    @Override
    public void cubesideMod$addStoredCommand(String message) {
        this.addRecentChat(message);
    }

    @Override
    public void cubesideMod$resetDuplicateMessageState() {
        duplicateMessageTracker.reset();
        clearPendingMessage();
    }

    @Unique
    public void playAFKSound() {
        if (minecraft.player != null) {
            SoundEvent sound = SoundEvent.createVariableRangeEvent(Identifier.fromNamespaceAndPath(CubesideClientFabric.MODID, "afk"));
            Vec3 pos = minecraft.player.position();
            minecraft.level.playLocalSound(pos.x, pos.y, pos.z, sound, SoundSource.PLAYERS, 0.2f, 1.0f, false);
        }
    }

    @Unique
    private GuiMessage withDuplicateCount(GuiMessage message, int duplicateCount) {
        MutableComponent text = message.content().copy();
        MutableComponent countText = Component.literal(formatDuplicateCount(duplicateCount));
        countText.setStyle(Style.EMPTY.withColor(TextColor.fromRgb(Configs.Chat.CountDuplicateMessagesColor.getColor().toVanillaRgb())));
        text.append(countText);
        return new GuiMessage(message.addedTime(), text, message.signature(), message.source(), message.tag());
    }

    @Unique
    private static String formatDuplicateCount(int duplicateCount) {
        DuplicateMessageFormatter.Result result = DuplicateMessageFormatter.format(Configs.Chat.CountDuplicateMessagesFormat.getStringValue(), duplicateCount);
        if (result.usedFallback()) {
            if (!invalidDuplicateFormatWarningLogged) {
                invalidDuplicateFormatWarningLogged = true;
                CubesideClientFabric.LOGGER.log(Level.WARN, "Invalid duplicate message count format; using default", result.error());
            }
        }
        return result.text();
    }

    @Unique
    private boolean persistVisibleMessage(GuiMessage message, boolean replaceNewest) {
        if (!Configs.Chat.SaveMessagesToDatabase.getBooleanValue()) {
            return false;
        }

        ChatDatabase chatDatabase = CubesideClientFabric.getChatDatabase();
        ClientLevel world = minecraft.level;
        if (chatDatabase == null || world == null) {
            return false;
        }

        try {
            RegistryOps<JsonElement> ops = world.registryAccess().createSerializationContext(JsonOps.INSTANCE);
            String serializedMessage = ComponentSerialization.CODEC.encode(message.content(), ops, ops.empty()).getOrThrow().toString();
            if (replaceNewest) {
                chatDatabase.replaceNewestMessage(serializedMessage);
            } else {
                chatDatabase.addMessageEntry(serializedMessage);
            }
            return true;
        } catch (Throwable e) {
            CubesideClientFabric.LOGGER.log(Level.WARN, "Message can not save to Database " + e.getMessage());
            return false;
        }
    }

    @Unique
    private void clearPendingMessage() {
        pendingOriginalMessage = null;
        pendingVisibleMessage = null;
        pendingDuplicateDecision = null;
        pendingAggregationEnabled = false;
    }
}
