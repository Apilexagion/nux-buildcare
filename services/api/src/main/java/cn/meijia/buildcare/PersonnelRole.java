package cn.meijia.buildcare;

/** 全局角色单选；项目成员关系不承载第二套角色。 */
public enum PersonnelRole {
    SUPER_ADMIN, ADMIN, PROJECT_MANAGER, DESIGNER, WORKER, CUSTOMER, AFTERSALES_REVIEWER;

    public static PersonnelRole parse(String role) {
        try { return valueOf(role == null ? "" : role); }
        catch (IllegalArgumentException exception) { throw new ApiException(400, "ROLE_INVALID", "请选择七类正式角色之一"); }
    }
    public boolean management() { return this == SUPER_ADMIN || this == ADMIN; }
    public boolean privileged() { return management(); }
    public boolean mayManage(PersonnelRole target) { return this == SUPER_ADMIN || this == ADMIN && target != SUPER_ADMIN; }
}
