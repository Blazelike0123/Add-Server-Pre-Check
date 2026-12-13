
package com.addserverprecheck.mixin;

import java.net.UnknownHostException;

import com.addserverprecheck.WhiteLoadingDotsWidget;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.ManageServerScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerStatusPinger;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.EventLoopGroupHolder;
import net.minecraft.util.Util;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ManageServerScreen.class)
public abstract class AddServerPrecheckMixin extends Screen {

    @Shadow @Final
    private ServerData serverData;

    @Shadow
    private EditBox nameEdit;

    @Shadow
    private EditBox ipEdit;

    @Shadow
    private Button addButton;

    @Unique
    private static final long addserverprecheck$CHECK_TIMEOUT = 10000L;

    @Unique
    private boolean addserverprecheck$checking = false;

    @Unique
    private boolean addserverprecheck$allowNextAdd = false;

    @Unique
    private boolean addserverprecheck$pingerReady = false;

    @Unique
    private long addserverprecheck$checkStartedAt;

    @Unique
    private String addserverprecheck$checkedAddress = "";

    @Unique
    private ServerStatusPinger addserverprecheck$pinger;

    @Unique
    private ServerData addserverprecheck$probeData;

    protected AddServerPrecheckMixin(Component title) {
        super(title);
    }

    @Inject(
            method = "onAdd",
            at = @At("HEAD"),
            cancellable = true
    )
    private void addserverprecheck$checkBeforeAdding(CallbackInfo ci) {

        if (this.addserverprecheck$allowNextAdd) {
            this.addserverprecheck$allowNextAdd = false;
            return;
        }

        ci.cancel();

        if (!this.addserverprecheck$checking) {
            this.addserverprecheck$beginCheck();
        }
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void addserverprecheck$restoreLoadingState(CallbackInfo ci) {

        if (this.addserverprecheck$checking) {
            this.addserverprecheck$applyLoadingState();
        }
    }

    @Inject(
            method = "extractRenderState",
            at = @At("HEAD")
    )
    private void addserverprecheck$tickValidation(
            GuiGraphicsExtractor graphics,
            CallbackInfo ci
    ) {

        if (!this.addserverprecheck$checking) {
            return;
        }

        if (this.addserverprecheck$pingerReady
                && this.addserverprecheck$pinger != null) {

            this.addserverprecheck$pinger.tick();
        }

        if (this.addserverprecheck$probeData != null) {

            ServerData.State state =
                    this.addserverprecheck$probeData.state();

            if (state == ServerData.State.SUCCESSFUL
                    || state == ServerData.State.INCOMPATIBLE) {

                this.addserverprecheck$finishSuccess();
                return;
            }

            if (state == ServerData.State.UNREACHABLE) {
                this.addserverprecheck$finishFailure(
                        "unreachable",
                        false
                );
                return;
            }
        }

        if (Util.getMillis() - this.addserverprecheck$checkStartedAt
                >= addserverprecheck$CHECK_TIMEOUT) {

            this.addserverprecheck$finishFailure(
                    "timeout",
                    !this.addserverprecheck$pingerReady
            );
        }
    }

    @Inject(
            method = "onClose",
            at = @At("HEAD"),
            cancellable = true
    )
    private void addserverprecheck$preventClosingWhileChecking(
            CallbackInfo ci
    ) {

        if (this.addserverprecheck$checking) {
            ci.cancel();
        }
    }

    @Unique
    private void addserverprecheck$beginCheck() {

        this.addserverprecheck$checking = true;
        this.addserverprecheck$pingerReady = false;

        this.addserverprecheck$checkStartedAt = Util.getMillis();

        String name = this.nameEdit.getValue();
        String address = this.ipEdit.getValue();

        this.addserverprecheck$checkedAddress = address.trim();

        this.serverData.name = name;
        this.serverData.ip = address;

        ServerData localProbeData = new ServerData(
                name,
                address,
                ServerData.Type.OTHER
        );

        this.addserverprecheck$probeData = localProbeData;

        ServerStatusPinger localPinger = new ServerStatusPinger();

        this.addserverprecheck$pinger = localPinger;

        var client = this.minecraft;

        this.addserverprecheck$applyLoadingState();

        Thread validationThread = new Thread(() -> {

            try {

                localPinger.pingServer(
                        localProbeData,

                        () -> {},

                        () -> client.execute(() -> {

                            if (this.addserverprecheck$pinger == localPinger
                                    && this.addserverprecheck$checking) {

                                this.addserverprecheck$finishSuccess();
                            }
                        }),

                        EventLoopGroupHolder.remote(false)
                );

                client.execute(() ->
                        this.addserverprecheck$handlePingerReady(
                                localPinger,
                                localProbeData
                        )
                );

            } catch (UnknownHostException exception) {

                client.execute(() -> {

                    if (this.addserverprecheck$pinger == localPinger
                            && this.addserverprecheck$checking) {

                        this.addserverprecheck$finishFailure(
                                "hostname",
                                false
                        );

                    } else {
                        localPinger.removeAll();
                    }
                });

            } catch (RuntimeException exception) {

                client.execute(() -> {

                    if (this.addserverprecheck$pinger == localPinger
                            && this.addserverprecheck$checking) {

                        this.addserverprecheck$finishFailure(
                                "error",
                                false
                        );

                    } else {
                        localPinger.removeAll();
                    }
                });
            }

        }, "Add Server Precheck Validation");

        validationThread.setDaemon(true);
        validationThread.start();
    }

    @Unique
    private void addserverprecheck$handlePingerReady(
            ServerStatusPinger pinger,
            ServerData probeData
    ) {

        if (this.addserverprecheck$pinger != pinger
                || !this.addserverprecheck$checking) {

            pinger.removeAll();

            if (this.addserverprecheck$pinger == pinger) {
                this.addserverprecheck$pinger = null;
                this.addserverprecheck$probeData = null;
                this.addserverprecheck$pingerReady = false;
            }

            return;
        }

        this.addserverprecheck$pingerReady = true;

        if (probeData.state() == ServerData.State.INCOMPATIBLE
                || probeData.state() == ServerData.State.SUCCESSFUL) {

            this.addserverprecheck$finishSuccess();
            return;
        }

        if (probeData.state() == ServerData.State.UNREACHABLE) {
            this.addserverprecheck$finishFailure(
                    "unreachable",
                    false
            );
            return;
        }

        if (this.addserverprecheck$isUnknownHostResult(probeData)) {

            this.addserverprecheck$finishFailure(
                    "hostname",
                    false
            );
        }
    }

    @Unique
    private boolean addserverprecheck$isUnknownHostResult(
            ServerData data
    ) {

        if (data.motd == null) {
            return false;
        }

        String actualMessage = data.motd.getString();

        String expectedMessage = Component.translatable(
                "multiplayer.status.cannot_connect"
        ).getString();

        return actualMessage.equals(expectedMessage);
    }

    @Unique
    private void addserverprecheck$applyLoadingState() {

        for (var child : this.children()) {

            if (child instanceof AbstractWidget widget) {
                widget.active = false;
            }
        }

        this.nameEdit.setEditable(false);
        this.nameEdit.setFocused(false);

        this.ipEdit.setEditable(false);
        this.ipEdit.setFocused(false);

        this.addButton.setMessage(Component.empty());
        this.addButton.active = false;

        this.clearFocus();

        WhiteLoadingDotsWidget dots =
                new WhiteLoadingDotsWidget(this.font);

        dots.setX(
                this.addButton.getX()
                        + (this.addButton.getWidth() - dots.getWidth()) / 2
        );

        dots.setY(this.addButton.getY());

        this.addRenderableWidget(dots);
    }

    @Unique
    private void addserverprecheck$finishSuccess() {

        if (!this.addserverprecheck$checking) {
            return;
        }

        this.addserverprecheck$checking = false;

        this.addserverprecheck$cleanupPinger();

        this.addserverprecheck$allowNextAdd = true;

        ((ManageServerScreenAccessor) (Object) this)
                .addserverprecheck$invokeOnAdd();
    }

    @Unique
    private void addserverprecheck$finishFailure(
            String reason,
            boolean startupStillRunning
    ) {

        if (!this.addserverprecheck$checking) {
            return;
        }

        this.addserverprecheck$checking = false;

        if (!startupStillRunning) {
            this.addserverprecheck$cleanupPinger();
        }

        this.serverData.name = this.nameEdit.getValue();
        this.serverData.ip = this.ipEdit.getValue();

        boolean localAddress =
                this.addserverprecheck$isLoopbackAddress(
                        this.addserverprecheck$checkedAddress
                );

        Component title;
        Component message;

        if (localAddress) {

            title = Component.literal(
                    "No local Minecraft server found"
            );

            message = Component.literal(
                    "Nothing responded to the Minecraft status check "
                    + "on your computer at "
                    + this.addserverprecheck$checkedAddress
                    + ".\n\n"
                    + "Make sure a local Minecraft server is running "
                    + "and that the port is correct.\n\n"
                    + "Would you like to add this address anyway?"
            );

        } else if ("hostname".equals(reason)) {

            title = Component.literal("Hostname not found");

            message = Component.literal(
                    "Minecraft couldn't resolve this server address: "
                    + this.addserverprecheck$checkedAddress
                    + ".\n\n"
                    + "Check the spelling and your internet connection."
                    + "\n\n"
                    + "Would you like to add it anyway?"
            );

        } else if ("timeout".equals(reason)) {

            title = Component.literal("Connection timed out");

            message = Component.literal(
                    "The server didn't respond within 10 seconds. "
                    + "It might be offline, slow, or blocking status requests."
                    + "\n\n"
                    + "Would you like to add it anyway?"
            );

        } else if ("unreachable".equals(reason)) {

            title = Component.literal("Server unreachable");

            message = Component.literal(
                    "Minecraft couldn't establish a connection to "
                    + this.addserverprecheck$checkedAddress
                    + ".\n\n"
                    + "The server might be offline or unreachable."
                    + "\n\n"
                    + "Would you like to add it anyway?"
            );

        } else {

            title = Component.literal("Couldn't verify server");

            message = Component.literal(
                    "Something went wrong while checking "
                    + this.addserverprecheck$checkedAddress
                    + ".\n\n"
                    + "Would you like to add it anyway?"
            );
        }

        this.minecraft.gui.setScreen(
                new ConfirmScreen(
                        confirmed -> {

                            this.serverData.name = this.nameEdit.getValue();
                            this.serverData.ip = this.ipEdit.getValue();

                            this.minecraft.gui.setScreen(
                                    (Screen) (Object) this
                            );

                            if (confirmed) {

                                this.addserverprecheck$allowNextAdd = true;

                                ((ManageServerScreenAccessor)
                                        (Object) this)
                                        .addserverprecheck$invokeOnAdd();
                            }
                        },

                        title,
                        message,

                        Component.literal("Add Anyway"),
                        Component.literal("Go Back")
                )
        );
    }

    @Unique
    private boolean addserverprecheck$isLoopbackAddress(
            String enteredAddress
    ) {

        if (enteredAddress == null || enteredAddress.isBlank()) {
            return false;
        }

        String host = enteredAddress.trim();

        if (host.startsWith("[") && host.contains("]")) {

            host = host.substring(1, host.indexOf(']'));

        } else {

            int firstColon = host.indexOf(':');
            int lastColon = host.lastIndexOf(':');

            if (firstColon >= 0 && firstColon == lastColon) {
                host = host.substring(0, lastColon);
            }
        }

        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }

        return host.equalsIgnoreCase("localhost")
                || host.equalsIgnoreCase("localhost.localdomain")
                || host.equals("127.0.0.1")
                || host.startsWith("127.")
                || host.equals("::1")
                || host.equals("0:0:0:0:0:0:0:1");
    }

    @Unique
    private void addserverprecheck$cleanupPinger() {

        if (this.addserverprecheck$pinger != null) {
            this.addserverprecheck$pinger.removeAll();
            this.addserverprecheck$pinger = null;
        }

        this.addserverprecheck$probeData = null;
        this.addserverprecheck$pingerReady = false;
    }
}