-- 工程部负责人与项目经理业务权限完全等价，纳入正式角色白名单。
-- 仅放宽 p0_users 的角色 CHECK，不改数据、不删约束以外的对象。
ALTER TABLE p0_users
    DROP CHECK ck_p0_user_role,
    ADD CONSTRAINT ck_p0_user_role CHECK (role IN (
        'SUPER_ADMIN', 'ADMIN', 'PROJECT_MANAGER', 'ENGINEERING_LEAD',
        'DESIGNER', 'WORKER', 'CUSTOMER', 'AFTERSALES_REVIEWER'
    ));
