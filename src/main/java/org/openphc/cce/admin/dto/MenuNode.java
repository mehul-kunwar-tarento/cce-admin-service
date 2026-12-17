package org.openphc.cce.admin.dto;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.openphc.cce.admin.entity.Menu;
import org.openphc.cce.admin.entity.MenuType;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;

/** One sidebar item in GET /me/menus. A NAV holds its DETAIL pages in children; a DETAIL has none. */
public record MenuNode(
		UUID id,
		String key,
		String label,
		String path,
		String icon,
		MenuType type,
		// The API docs can't work out a list of this same type by themselves, so it is named here
		@ArraySchema(schema = @Schema(ref = "#/components/schemas/MenuNode")) List<MenuNode> children) {

	/** A node for this menu, with an empty children list to be filled by the caller. */
	public static MenuNode from(Menu menu) {
		return new MenuNode(menu.getId(), menu.getKey(), menu.getLabel(), menu.getPath(), menu.getIcon(),
				menu.getType(), new ArrayList<>());
	}

	/** A node for this menu, with an empty children list to be filled by the caller. */
	public static MenuNode from(MenuSnapshot menu) {
		return new MenuNode(menu.id(), menu.key(), menu.label(), menu.path(), menu.icon(), menu.type(),
				new ArrayList<>());
	}
}
