package cn.ac.fage.accessmesh.gateway.cache;

import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys.MarkerKey;
import org.springframework.stereotype.Component;

/** 路由表层的在途回源登记（取消感知的单飞去重，T-ACCESS-181）。 */
@Component
public class AdmissionRoutesLoadRegistry extends InterfaceSnapshotLoadRegistry<MarkerKey, AdmissionRoutesSnapshot> {
}
