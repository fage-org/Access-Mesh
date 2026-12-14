package cn.ac.fage.accessmesh.gateway.cache;

import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys.MarkerKey;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import org.springframework.stereotype.Component;

/** 候选层的在途回源登记（取消感知的单飞去重，T-ACCESS-181）。 */
@Component
public class AdmissionCandidatesLoadRegistry
    extends InterfaceSnapshotLoadRegistry<MarkerKey, InterfaceAdmissionCandidatesResp> {
}
