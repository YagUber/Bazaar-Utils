package com.github.mkram17.bazaarutils.features.notification.order;

import com.github.mkram17.bazaarutils.BazaarUtils;
import com.github.mkram17.bazaarutils.config.features.notification.NotificationsConfig;
import com.github.mkram17.bazaarutils.config.features.notification.OrderNotificationRule;
import com.github.mkram17.bazaarutils.data.stored.ProfileKey;
import com.github.mkram17.bazaarutils.utils.Describable;
import com.github.mkram17.bazaarutils.utils.bazaar.BazaarChatCommand;
import com.github.mkram17.bazaarutils.utils.bazaar.market.TransactionType;
import com.github.mkram17.bazaarutils.utils.bazaar.market.order.Order;
import com.github.mkram17.bazaarutils.utils.minecraft.sound.SoundHolder;
import com.github.mkram17.bazaarutils.utils.notifications.BusPayload;
import com.github.mkram17.bazaarutils.utils.notifications.NotificationArtifact;
import com.github.mkram17.bazaarutils.utils.notifications.NotificationBatchBuffer;
import com.github.mkram17.bazaarutils.utils.notifications.NotificationBusType;
import com.github.mkram17.bazaarutils.utils.notifications.NotificationRoute;
import com.github.mkram17.bazaarutils.utils.notifications.OrderNotificationTopic;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import org.jetbrains.annotations.NotNull;
import tech.thatgravyboat.skyblockapi.api.location.LocationAPI;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * Renders single or batched {@link OrderNotificationSubject}s into a {@link NotificationArtifact}
 * using an immutable snapshot of the triggering {@link OrderNotificationRule}'s presentation fields.
 */
public final class OrderNotificationRenderer implements NotificationBatchBuffer.Renderer<OrderNotificationSubject> {
    private record TopicStyle(
            @NotNull String titleLabel,
            @NotNull String chatLead,
            @NotNull String batchSuffix,
            @NotNull String shortVerb,
            @NotNull ChatFormatting color
    ) {}

    private final @NotNull Duration toastDuration;
    private final int titleFadeInTicks;
    private final int titleStayTicks;
    private final int titleFadeOutTicks;
    private final @NotNull SoundHolder soundHolder;
    private final @NotNull BazaarChatCommand clickCommand;
    private final @NotNull BazaarChatCommand autoCommand;

    private OrderNotificationRenderer(
            @NotNull Duration toastDuration,
            int titleFadeInTicks,
            int titleStayTicks,
            int titleFadeOutTicks,
            @NotNull SoundHolder soundHolder,
            @NotNull BazaarChatCommand clickCommand,
            @NotNull BazaarChatCommand autoCommand
    ) {
        this.toastDuration = toastDuration;
        this.titleFadeInTicks = titleFadeInTicks;
        this.titleStayTicks = titleStayTicks;
        this.titleFadeOutTicks = titleFadeOutTicks;
        this.soundHolder = soundHolder;
        this.clickCommand = clickCommand;
        this.autoCommand = autoCommand;
    }

    public static @NotNull OrderNotificationRenderer snapshot(@NotNull OrderNotificationRule rule) {
        Duration duration = NotificationsConfig.CHANNELS.toastDuration();
        int fadeIn = Math.max(0, NotificationsConfig.CHANNELS.titleFadeInTicks);
        int stay = Math.max(1, NotificationsConfig.CHANNELS.titleStayTicks);
        int fadeOut = Math.max(0, NotificationsConfig.CHANNELS.titleFadeOutTicks);
        BazaarChatCommand click = rule.clickCommand != null ? rule.clickCommand : BazaarChatCommand.SEARCH_ITEM;
        BazaarChatCommand auto = rule.autoCommand != null ? rule.autoCommand : BazaarChatCommand.OPEN_ORDERS;
        return new OrderNotificationRenderer(duration, fadeIn, stay, fadeOut, rule.snapshotSoundHolder(), click, auto);
    }

    @Override
    public @NotNull NotificationArtifact render(
            @NotNull List<OrderNotificationSubject> subjects,
            @NotNull NotificationRoute route
    ) {
        if (subjects.isEmpty()) {
            throw new IllegalArgumentException("subjects must not be empty");
        }

        OrderNotificationSubject lead = subjects.getLast();
        int batchSize = subjects.size();
        long distinctOrders = subjects.stream().map(s -> s.order().id()).distinct().count();
        int totalFilledDelta = subjects.stream().mapToInt(OrderNotificationSubject::filledDelta).sum();
        boolean singleOrder = distinctOrders <= 1;
        boolean isCurrentProfile = lead.isCurrentProfile();
        NotificationArtifact.Builder builder = NotificationArtifact.builder(lead, batchSize);

        boolean needsToast = route.isBusEnabled(NotificationBusType.TOAST);
        boolean needsTitle = route.isBusEnabled(NotificationBusType.TITLE);
        if (needsToast || needsTitle) {
            MutableComponent screenTitle = singleOrder
                    ? formatSingleScreenTitle(lead)
                    : formatBatchedScreenTitle(lead, (int) distinctOrders);
            MutableComponent screenSubtitle = singleOrder
                    ? formatSingleScreenSubtitle(lead)
                    : formatBatchedScreenSubtitle(lead.topic());
            Component taggedTitle = withProfilePrefix(screenTitle, lead.profileKey(), isCurrentProfile);

            if (needsToast) {
                builder.put(new BusPayload.Toast(
                        taggedTitle,
                        screenSubtitle,
                        lead.icon(),
                        toastDuration,
                        lead.batchKey()
                ));
            }

            if (needsTitle) {
                builder.put(new BusPayload.Title(taggedTitle, screenSubtitle, titleFadeInTicks, titleStayTicks, titleFadeOutTicks));
            }
        }

        boolean needsChat = route.isBusEnabled(NotificationBusType.CHAT);
        boolean needsOs = route.isBusEnabled(NotificationBusType.OS);
        if (needsChat || needsOs) {
            MutableComponent chatCore = singleOrder
                    ? formatSingleChat(lead, totalFilledDelta)
                    : formatBatchedChat(lead, (int) distinctOrders, totalFilledDelta);
            MutableComponent taggedChat = withProfilePrefix(chatCore, lead.profileKey(), isCurrentProfile);

            if (needsChat) {
                builder.put(new BusPayload.Chat(formatClickableChat(taggedChat, lead.productDisplayName(), isCurrentProfile)));
            }

            if (needsOs) {
                BusPayload.Os.Urgency urgency = (lead.topic() == OrderNotificationTopic.OUTBID || lead.topic() == OrderNotificationTopic.MATCHED)
                        ? BusPayload.Os.Urgency.NORMAL
                        : BusPayload.Os.Urgency.LOW;
                builder.put(new BusPayload.Os(BazaarUtils.MOD_NAME, taggedChat.getString(), urgency));
            }
        }

        if (route.isBusEnabled(NotificationBusType.SOUND)) {
            builder.put(new BusPayload.Sound(soundHolder));
        }

        if (route.isBusEnabled(NotificationBusType.COMMAND)) {
            builder.put(autoCommand.toPayload(lead.productDisplayName()));
        }

        return builder.build();
    }

    private static @NotNull TopicStyle styleOf(@NotNull OrderNotificationTopic topic) {
        return switch (topic) {
            case COMPETITIVE -> new TopicStyle("Competitive", "Competitive! ", " are now top offers", "competitive", ChatFormatting.GREEN);
            case MATCHED -> new TopicStyle("Matched", "Matched! ", " now match the best price", "matched", ChatFormatting.YELLOW);
            case OUTBID -> new TopicStyle("Outbid", "Outbid! ", " are no longer top offers", "outbid", ChatFormatting.RED);
            case PARTIALLY_FILLED -> new TopicStyle("Partially Filled", "Partially Filled! ", " are partially filled", "partial fill", ChatFormatting.YELLOW);
            case FILLED -> new TopicStyle("Filled", "Filled! ", " were completely filled", "filled", ChatFormatting.GREEN);
            case EXPIRED -> new TopicStyle("Expired", "Expired! ", " expired", "expired", ChatFormatting.RED);
        };
    }

    private static @NotNull MutableComponent withProfilePrefix(
            @NotNull MutableComponent content,
            @NotNull ProfileKey profileKey,
            boolean isCurrentProfile
    ) {
        if (isCurrentProfile) {
            return content;
        }
        return Component.literal("[" + profileKey.profileName() + "] ")
                .withStyle(ChatFormatting.GRAY)
                .append(content);
    }

    private static @NotNull ChatFormatting sideColor(@NotNull Order order) {
        return order.side() == TransactionType.Side.BUY ? ChatFormatting.GREEN : ChatFormatting.GOLD;
    }

    private static @NotNull String sideLabel(@NotNull Order order) {
        return order.side() == TransactionType.Side.BUY ? "Buy Order" : "Sell Offer";
    }

    private static @NotNull String possessive(@NotNull Order order) {
        return order.attribution().isConfirmedPeer() ? "Their" : "Your";
    }

    private static int fillPercent(@NotNull Order order) {
        return order.originalAmount() > 0 ? (order.filledAmount() * 100 / order.originalAmount()) : 0;
    }

    private static void appendPrice(@NotNull MutableComponent target, @NotNull Order order) {
        if (order.hasKnownPrice()) {
            target.append(Component.literal(" @ ").withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(Describable.formatPrice(order.pricePerItem())).withStyle(ChatFormatting.GOLD));
        }
    }

    private static @NotNull MutableComponent formatSingleScreenTitle(@NotNull OrderNotificationSubject subject) {
        if (subject.topic() == OrderNotificationTopic.PARTIALLY_FILLED) {
            return Component.literal(fillPercent(subject.order()) + "% filled").withStyle(ChatFormatting.YELLOW);
        }
        TopicStyle style = styleOf(subject.topic());
        return Component.literal(style.titleLabel()).withStyle(style.color());
    }

    private static @NotNull MutableComponent formatSingleScreenSubtitle(@NotNull OrderNotificationSubject subject) {
        Order order = subject.order();
        MutableComponent subtitle = Component.literal(subject.productDisplayName()).withStyle(sideColor(order));
        appendPrice(subtitle, order);
        return subtitle;
    }

    private static @NotNull MutableComponent formatSingleChat(@NotNull OrderNotificationSubject subject, int filledDelta) {
        Order order = subject.order();
        String product = subject.productDisplayName();

        if (subject.topic() == OrderNotificationTopic.PARTIALLY_FILLED) {
            int pct = fillPercent(order);
            MutableComponent chat = Component.literal(pct + "%! ").withStyle(ChatFormatting.YELLOW)
                    .append(Component.literal(possessive(order) + " ").withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(sideLabel(order)).withStyle(sideColor(order)))
                    .append(Component.literal(" filled ").withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(String.format(Locale.US, "+%,d× ", filledDelta)).withStyle(ChatFormatting.GREEN))
                    .append(Component.literal(product).withStyle(ChatFormatting.WHITE));
            appendPrice(chat, order);
            chat.append(Component.literal(String.format(Locale.US, " (%,d/%,d)", order.filledAmount(), order.originalAmount()))
                    .withStyle(ChatFormatting.DARK_GRAY));
            return chat;
        }

        TopicStyle style = styleOf(subject.topic());
        String verbPhrase = switch (subject.topic()) {
            case COMPETITIVE -> " is now the top offer for ";
            case MATCHED -> " now matches the best price for ";
            case OUTBID -> " is no longer the top offer for ";
            case FILLED -> " was completely filled — ";
            case EXPIRED -> " expired — ";
            case PARTIALLY_FILLED -> " filled ";
        };

        MutableComponent chat = Component.literal(style.chatLead()).withStyle(style.color())
                .append(Component.literal(possessive(order) + " ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(sideLabel(order)).withStyle(sideColor(order)))
                .append(Component.literal(verbPhrase).withStyle(ChatFormatting.GRAY))
                .append(Component.literal(String.format(Locale.US, "%,d× ", order.originalAmount())).withStyle(ChatFormatting.GREEN))
                .append(Component.literal(product).withStyle(ChatFormatting.WHITE));
        appendPrice(chat, order);
        return chat;
    }

    private static @NotNull MutableComponent formatBatchedScreenTitle(
            @NotNull OrderNotificationSubject lead,
            int orderCount
    ) {
        return Component.literal(String.format(Locale.US, "%,d× %s", orderCount, lead.productDisplayName()))
                .withStyle(sideColor(lead.order()));
    }

    private static @NotNull MutableComponent formatBatchedScreenSubtitle(@NotNull OrderNotificationTopic topic) {
        TopicStyle style = styleOf(topic);
        return Component.literal(style.shortVerb()).withStyle(style.color());
    }

    private static @NotNull MutableComponent formatBatchedChat(
            @NotNull OrderNotificationSubject lead,
            int orderCount,
            int totalFilledDelta
    ) {
        Order order = lead.order();
        TopicStyle style = styleOf(lead.topic());
        String pluralSide = order.side() == TransactionType.Side.BUY ? "Buy Orders" : "Sell Offers";

        MutableComponent chat = Component.literal(style.chatLead()).withStyle(style.color())
                .append(Component.literal(String.format(Locale.US, "%,d ", orderCount)).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(pluralSide).withStyle(sideColor(order)))
                .append(Component.literal(" for ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(lead.productDisplayName()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(style.batchSuffix()).withStyle(ChatFormatting.GRAY));
        if (lead.topic() == OrderNotificationTopic.PARTIALLY_FILLED && totalFilledDelta > 0) {
            chat.append(Component.literal(String.format(Locale.US, " (+%,d×)", totalFilledDelta))
                    .withStyle(ChatFormatting.GREEN));
        }
        return chat;
    }

    private @NotNull Component formatClickableChat(
            @NotNull MutableComponent chatLine,
            @NotNull String productDisplayName,
            boolean isCurrentProfile
    ) {
        if (!isCurrentProfile || !LocationAPI.INSTANCE.isOnSkyBlock()) {
            return chatLine;
        }
        return Component.empty()
                .append(chatLine)
                .append(Component.literal(" "))
                .append(clickCommand.clickHint())
                .withStyle(style -> style
                        .withClickEvent(clickCommand.toClickEvent(productDisplayName))
                        .withHoverEvent(new HoverEvent.ShowText(clickCommand.getTooltip())));
    }
}
