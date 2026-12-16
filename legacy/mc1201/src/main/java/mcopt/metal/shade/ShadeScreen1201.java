/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */

package mcopt.metal.shade;

import java.util.List;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * 1.20.1: the shader settings (the pause menu's "Shaders..."). A row of page tabs (Options1201.PAGES), the page's options
 * in two columns (on / off and choices cycle on click, gains are sliders), Reset and Done. Changes apply at once (the
 * system property; switches marked * at the next start) and are written to config/mcopt.properties on closing.
 */
public final class ShadeScreen1201 extends Screen {
	private final Screen parent;
	private int page;

	public ShadeScreen1201(Screen parent) {
		super(Component.literal(ShadeLang.t("Ajustes de shaders", "Shader settings")));
		this.parent = parent;
	}

	@Override
	protected void init() {
		List<Options1201.Page> pages = Options1201.PAGES;
		int tabW = Math.min(100, (this.width - 20) / pages.size() - 4), tabsX = this.width / 2 - (pages.size() * (tabW + 4) - 4) / 2;
		for (int i = 0; i < pages.size(); i++) {
			int p = i;
			Button tab = Button.builder(Component.literal(pages.get(i).title()), b -> {
				this.page = p;
				this.rebuildWidgets();
			}).bounds(tabsX + i * (tabW + 4), 32, tabW, 20).build();
			tab.active = i != this.page;
			this.addRenderableWidget(tab);
		}
		List<ShadeOption> options = pages.get(this.page).options();
		for (int i = 0; i < options.size(); i++) {
			int x = this.width / 2 + (i % 2 == 0 ? -155 : 5), y = 64 + (i / 2) * 24;
			AbstractWidget w = widget(options.get(i), x, y);
			String tip = options.get(i).tooltip();
			if (tip != null) w.setTooltip(Tooltip.create(Component.literal(tip)));
			this.addRenderableWidget(w);
		}
		this.addRenderableWidget(Button.builder(Component.literal(ShadeLang.t("Restablecer página", "Reset page")), b -> {
			for (ShadeOption o : pages.get(this.page).options()) o.reset();
			this.rebuildWidgets();
		}).bounds(this.width / 2 - 155, this.height - 27, 150, 20).build());
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).bounds(this.width / 2 + 5, this.height - 27, 150, 20).build());
	}

	private static AbstractWidget widget(ShadeOption o, int x, int y) {
		if (o.kind == ShadeOption.Kind.SLIDER) {
			return new AbstractSliderButton(x, y, 150, 20, Component.empty(), (o.pos() - o.min) / (double) Math.max(o.max - o.min, 1)) {
				{
					this.updateMessage();
				}

				private int position() {
					return o.min + (int) Math.round(this.value * (o.max - o.min));
				}

				@Override
				protected void updateMessage() {
					this.setMessage(Component.literal(o.caption() + ": " + o.valueText(position())));
				}

				@Override
				protected void applyValue() {
					o.set(position());
				}
			};
		}
		return Button.builder(label(o), b -> {
			o.set(o.pos() >= o.max ? o.min : o.pos() + 1);
			b.setMessage(label(o));
		}).bounds(x, y, 150, 20).build();
	}

	private static Component label(ShadeOption o) {
		return Component.literal(o.caption() + ": " + o.valueText(o.pos()));
	}

	@Override
	public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
		this.renderBackground(g);
		g.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
		g.drawCenteredString(this.font, Component.literal(ShadeLang.t("* Se aplica al reiniciar el juego.", "* Applies after restarting the game.")),
			this.width / 2, this.height - 42, 0xA0A0A0);
		super.render(g, mouseX, mouseY, partialTick);
	}

	@Override
	public void removed() {
		ShadeSettings.save(this.minecraft.gameDirectory.toPath());
	}

	@Override
	public void onClose() {
		this.minecraft.setScreen(this.parent);
	}
}
