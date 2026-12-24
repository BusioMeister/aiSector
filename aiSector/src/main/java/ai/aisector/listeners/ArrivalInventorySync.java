package ai.aisector.listeners;

import io.papermc.paper.connection.PlayerCommonConnection;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.logging.Level;

/** Keeps Paper's locally loaded inventory off the wire during a durable arrival. */
final class ArrivalInventorySync implements InvocationHandler {
    private static final String NAME = "aisector-arrival-inventory";
    private static final String BUNDLE = "ClientboundBundlePacket";
    private static final Set<String> INVENTORY = Set.of(
            "ClientboundContainerSetContentPacket", "ClientboundContainerSetSlotPacket",
            "ClientboundSetCursorItemPacket", "ClientboundSetHeldSlotPacket",
            "ClientboundSetPlayerInventoryPacket");
    private static final Set<String> INVENTORY_INPUT = Set.of(
            "ServerboundContainerClickPacket", "ServerboundSetCarriedItemPacket",
            "ServerboundSetCreativeModeSlotPacket", "ServerboundPlayerActionPacket",
            "ServerboundPickItemFromBlockPacket", "ServerboundPickItemFromEntityPacket",
            "ServerboundUseItemPacket", "ServerboundUseItemOnPacket",
            "ServerboundAttackPacket", "ServerboundInteractPacket");

    private final Object pipeline;
    private final Executor eventLoop;
    private final Class<?> pipelineType;
    private final Class<?> contextType;
    private final Class<?> promiseType;
    private final Class<?> bundleType;
    // Accessed only by the server channel's event loop.
    private List<Object> publication;

    ArrivalInventorySync(Object channel, Class<?> channelType, Class<?> bundleType)
            throws ReflectiveOperationException {
        // The plugin's own Netty is shaded. The Minecraft channel uses Paper's Netty.
        String netty = channelType.getPackageName();
        ClassLoader server = channelType.getClassLoader();
        pipelineType = server.loadClass(netty + ".ChannelPipeline");
        contextType = server.loadClass(netty + ".ChannelHandlerContext");
        promiseType = server.loadClass(netty + ".ChannelPromise");
        this.bundleType = bundleType;
        pipeline = channelType.getMethod("pipeline").invoke(channel);
        eventLoop = (Executor) channelType.getMethod("eventLoop").invoke(channel);
        Object handler = Proxy.newProxyInstance(server, new Class<?>[]{
                server.loadClass(netty + ".ChannelOutboundHandler"),
                server.loadClass(netty + ".ChannelInboundHandler")}, this);
        pipelineType.getMethod("addBefore", String.class, String.class, server.loadClass(netty + ".ChannelHandler"))
                .invoke(pipeline, "packet_handler", NAME, handler);
    }

    static void hold(PlayerCommonConnection connection) {
        try {
            Object minecraft = paperConnection(connection);
            Field channel = minecraft.getClass().getField("channel");
            new ArrivalInventorySync(channel.get(minecraft), channel.getType(),
                    connection.getClass().getClassLoader().loadClass("net.minecraft.network.protocol.game." + BUNDLE));
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Could not hold Paper's initial inventory", error);
        }
    }

    static void publish(Player player, boolean durableArrival) {
        try {
            var connection = player.getConnection();
            Object minecraft = paperConnection(connection);
            Field channelField = minecraft.getClass().getField("channel");
            Object channel = channelField.get(minecraft);
            Object pipeline = channelField.getType().getMethod("pipeline").invoke(channel);
            Object handler = channelField.getType().getClassLoader()
                    .loadClass(channelField.getType().getPackageName() + ".ChannelPipeline")
                    .getMethod("get", String.class).invoke(pipeline, NAME);
            if (handler == null) {
                if (durableArrival) throw new IllegalStateException("Durable arrival has no inventory gate");
                return;
            }
            // These writes are queued between the two tasks on the same connection. Bundle the
            // final held slot and complete menu so the client applies them in one update.
            var gate = (ArrivalInventorySync) Proxy.getInvocationHandler(handler);
            gate.publishInventory(() -> {
                player.getInventory().setHeldItemSlot(player.getInventory().getHeldItemSlot());
                player.updateInventory();
            });
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Could not publish the restored inventory", error);
        }
    }

    private static Object paperConnection(PlayerCommonConnection connection) throws ReflectiveOperationException {
        Class<?> type = connection.getClass().getClassLoader()
                .loadClass("io.papermc.paper.connection.ReadablePlayerCookieConnectionImpl");
        Field field = type.getDeclaredField("connection");
        field.setAccessible(true);
        return field.get(connection);
    }

    void publishInventory(Runnable sendInventory) {
        eventLoop.execute(() -> publication = new ArrayList<>());
        sendInventory.run();
        eventLoop.execute(this::finishPublication);
    }

    private void finishPublication() {
        try {
            if (publication.stream().noneMatch(packet -> packetName(packet).equals("ClientboundContainerSetContentPacket"))
                    || publication.stream().noneMatch(packet -> packetName(packet).equals("ClientboundSetHeldSlotPacket"))) {
                throw new IllegalStateException("Paper did not send a complete final inventory");
            }
            Object bundle = bundleType.getConstructor(Iterable.class).newInstance(List.copyOf(publication));
            pipelineType.getMethod("remove", String.class).invoke(pipeline, NAME);
            pipelineType.getMethod("writeAndFlush", Object.class).invoke(pipeline, bundle);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Bukkit.getLogger().log(Level.SEVERE, "Could not send Paper's final sector inventory", error);
            try {
                pipelineType.getMethod("close").invoke(pipeline);
            } catch (ReflectiveOperationException closeError) {
                Bukkit.getLogger().log(Level.SEVERE, "Could not close the failed sector connection", closeError);
            }
        } finally {
            publication = null;
        }
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            return switch (method.getName()) {
                case "handlerAdded", "handlerRemoved" -> null;
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> NAME;
                case "write" -> write(args[0], args[1], args[2]);
                case "channelRead" -> INVENTORY_INPUT.contains(packetName(args[1])) ? null
                        : contextType.getMethod("fireChannelRead", Object.class).invoke(args[0], args[1]);
                default -> forward(method, args);
            };
        } catch (InvocationTargetException error) {
            throw error.getCause();
        }
    }

    private Object write(Object context, Object packet, Object promise) throws ReflectiveOperationException {
        if (INVENTORY.contains(packetName(packet))) {
            if (publication != null) publication.add(packet);
            return promiseType.getMethod("setSuccess").invoke(promise);
        }
        if (bundleType.isInstance(packet)) {
            var remaining = new ArrayList<>();
            boolean filtered = false;
            for (Object child : (Iterable<?>) bundleType.getMethod("subPackets").invoke(packet)) {
                if (INVENTORY.contains(packetName(child))) {
                    if (publication != null) publication.add(child);
                    filtered = true;
                } else {
                    remaining.add(child);
                }
            }
            if (filtered) {
                if (remaining.isEmpty()) return promiseType.getMethod("setSuccess").invoke(promise);
                packet = bundleType.getConstructor(Iterable.class).newInstance(remaining);
            }
        }
        return contextType.getMethod("write", Object.class, promiseType).invoke(context, packet, promise);
    }

    private Object forward(Method method, Object[] args) throws ReflectiveOperationException {
        String name = method.getName();
        if (name.startsWith("channel") || name.equals("exceptionCaught") || name.equals("userEventTriggered")) {
            name = "fire" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
        }
        return contextType.getMethod(name, Arrays.copyOfRange(method.getParameterTypes(), 1,
                method.getParameterCount())).invoke(args[0], Arrays.copyOfRange(args, 1, args.length));
    }

    private static String packetName(Object packet) {
        return packet.getClass().getSimpleName();
    }
}
