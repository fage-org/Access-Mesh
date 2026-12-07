package cn.ac.fage.accessmesh.access.menu.service;

import cn.ac.fage.accessmesh.access.menu.dto.req.MenuCreateReq;
import cn.ac.fage.accessmesh.access.menu.dto.req.MenuUpdateReq;

/**
 * 菜单写编排：类型级 {@code MENU:*} 门禁 + 菜单树自身维护；菜单不做 resource_entity 投影（T-ACCESS-170）。
 */
public interface MenuWriteAppService {

    Long createMenu(MenuCreateReq req);

    void updateMenu(MenuUpdateReq req);

    void deleteMenu(Long id);
}
