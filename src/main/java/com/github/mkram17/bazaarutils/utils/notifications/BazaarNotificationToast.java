package com.github.mkram17.bazaarutils.utils.notifications;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastManager;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Native Minecraft 26.2 {@link Toast} using the nine-sliced {@code toast/now_playing} sprite
 * (clean dark frame with symmetric 4px borders and no baked-in icon), optional {@link ItemStack}
 * icon, wrapped body lines, and in-place token updates.
 */
public final class BazaarNotificationToast implements Toast {
    private static final Identifier BACKGROUND_SPRITE = Identifier.withDefaultNamespace("toast/now_playing");
    private static final int MIN_WIDTH = 160;
    private static final int MAX_WIDTH = 240;
    private static final int ICON_SIZE = 16;
    private static final int ICON_X = 8;
    private static final int PADDING_X = 8;
    private static final int PADDING_Y = 7;
    private static final int LINE_HEIGHT = 12;
    private static final int TITLE_COLOR = 0xFFFFFF00;
    private static final int BODY_COLOR = 0xFFFFFFFF;

    private final @NotNull Object token;
    private final int maxSlots;

    private @NotNull FormattedCharSequence titleLine = FormattedCharSequence.EMPTY;
    private @Nullable ItemStack icon;
    private long displayDurationMs;

    private @NotNull List<FormattedCharSequence> bodyLines = List.of();
    private int computedWidth = MIN_WIDTH;
    private int computedHeight = SLOT_HEIGHT;
    private long lastChangedAt = -1L;
    private boolean resetTimer;
    private @NotNull Visibility wantedVisibility = Visibility.SHOW;

    public BazaarNotificationToast(@NotNull BusPayload.Toast payload) {
        this.token = payload.replacementToken() != null ? payload.replacementToken() : NO_TOKEN;
        applyPayload(payload, false);
        this.maxSlots = occcupiedSlotCount();
    }

    public void updatePayload(@NotNull BusPayload.Toast payload) {
        applyPayload(payload, true);
        this.resetTimer = true;
        this.wantedVisibility = Visibility.SHOW;
    }

    private void applyPayload(@NotNull BusPayload.Toast payload, boolean inPlaceUpdate) {
        this.icon = payload.icon();
        this.displayDurationMs = payload.displayDuration().toMillis();
        recomputeLayout(payload.title(), payload.body(), inPlaceUpdate);
    }

    private void recomputeLayout(
            @NotNull Component title,
            @Nullable Component body,
            boolean inPlaceUpdate
    ) {
        Minecraft client = Minecraft.getInstance();
        Font font = client != null ? client.font : null;
        int textLeft = icon != null ? (ICON_X + ICON_SIZE + 6) : PADDING_X;

        if (font == null) {
            this.titleLine = title.getVisualOrderText();
            this.bodyLines = List.of();
            this.computedWidth = MIN_WIDTH;
            this.computedHeight = SLOT_HEIGHT;
            return;
        }

        int maxTextWidth = MAX_WIDTH - textLeft - PADDING_X;
        int titleWidth = font.width(title);
        if (titleWidth > maxTextWidth) {
            List<FormattedCharSequence> splitTitle = font.split(title, maxTextWidth);
            this.titleLine = splitTitle.isEmpty() ? FormattedCharSequence.EMPTY : splitTitle.getFirst();
            titleWidth = font.width(this.titleLine);
        } else {
            this.titleLine = title.getVisualOrderText();
        }

        List<FormattedCharSequence> rawBodyLines = (body != null && !body.getString().isEmpty())
                ? font.split(body, maxTextWidth)
                : List.of();
        int maxLines = inPlaceUpdate ? Math.max(1, (maxSlots * SLOT_HEIGHT - 20) / LINE_HEIGHT) : 2;
        this.bodyLines = rawBodyLines.size() > maxLines ? rawBodyLines.subList(0, maxLines) : rawBodyLines;

        int widestLine = titleWidth;
        for (FormattedCharSequence line : bodyLines) {
            widestLine = Math.max(widestLine, font.width(line));
        }

        this.computedWidth = Math.clamp(textLeft + widestLine + PADDING_X, MIN_WIDTH, MAX_WIDTH);
        // Matches vanilla SystemToast: 20 + max(bodyLines, 1) * 12 -> 32px (1 slot) for 0-1 body lines, 44px for 2.
        int desiredHeight = 20 + Math.max(bodyLines.size(), 1) * LINE_HEIGHT;
        this.computedHeight = inPlaceUpdate
                ? Math.min(desiredHeight, maxSlots * SLOT_HEIGHT)
                : desiredHeight;
    }

    @Override
    public @NotNull Object getToken() {
        return token;
    }

    @Override
    public int width() {
        return computedWidth;
    }

    @Override
    public int height() {
        return computedHeight;
    }

    @Override
    public float yPos(int firstSlotIndex) {
        return firstSlotIndex * (float) SLOT_HEIGHT;
    }

    @Override
    public @NotNull Visibility getWantedVisibility() {
        return wantedVisibility;
    }

    @Override
    public void update(@NotNull ToastManager manager, long fullyVisibleForMs) {
        if (lastChangedAt < 0L || resetTimer) {
            lastChangedAt = fullyVisibleForMs;
            resetTimer = false;
        }
        double effectiveDuration = displayDurationMs * manager.getNotificationDisplayTimeMultiplier();
        this.wantedVisibility = (fullyVisibleForMs - lastChangedAt) >= effectiveDuration
                ? Visibility.HIDE
                : Visibility.SHOW;
    }

    @Override
    public void extractRenderState(@NotNull GuiGraphicsExtractor graphics, @NotNull Font font, long fullyVisibleForMs) {
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, BACKGROUND_SPRITE, 0, 0, width(), height());

        int textX = PADDING_X;
        if (icon != null) {
            int iconY = (height() - ICON_SIZE) / 2;
            graphics.fakeItem(icon, ICON_X, iconY);
            textX = ICON_X + ICON_SIZE + 6;
        }

        if (bodyLines.isEmpty()) {
            int titleY = (height() - font.lineHeight) / 2;
            graphics.text(font, titleLine, textX, titleY, TITLE_COLOR, false);
            return;
        }

        graphics.text(font, titleLine, textX, PADDING_Y, TITLE_COLOR, false);
        int lineY = PADDING_Y + LINE_HEIGHT;
        for (FormattedCharSequence line : bodyLines) {
            graphics.text(font, line, textX, lineY, BODY_COLOR, false);
            lineY += LINE_HEIGHT;
        }
    }
}
