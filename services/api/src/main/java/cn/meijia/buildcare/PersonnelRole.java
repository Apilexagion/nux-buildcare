package cn.meijia.buildcare;

/** 全局角色单选；项目成员关系不承载第二套角色。 */
public enum PersonnelRole {
    SUPER_ADMIN, ADMIN, PROJECT_MANAGER, ENGINEERING_LEAD, DESIGNER, WORKER, CUSTOMER, AFTERSALES_REVIEWER;

    public static PersonnelRole parse(String role) {
        try { return valueOf(role == null ? "" : role); }
        catch (IllegalArgumentException exception) { throw new ApiException(400, "ROLE_INVALID", "请选择八类正式角色之一"); }
    }
    public boolean management() { return this == SUPER_ADMIN || this == ADMIN; }
    public boolean privileged() { return management(); }
    /** 工程部负责人与项目经理在所有业务权限上等价，仅名称不同。 */
    public boolean projectManager() { return this == PROJECT_MANAGER || this == ENGINEERING_LEAD; }
    /** 供以字符串保存角色的鉴权点复用，避免各处硬编码两类角色。 */
    public static boolean isProjectManager(String role) { return "PROJECT_MANAGER".equals(role) || "ENGINEERING_LEAD".equals(role); }
    public boolean mayManage(PersonnelRole target) { return this == SUPER_ADMIN || this == ADMIN && target != SUPER_ADMIN; }
}
