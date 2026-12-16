package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class PersonnelRoleTest {
    @Test void eightRolesFollowPersonnelMatrixAndMemberIsNotAvailable() {
        assertEquals(8, PersonnelRole.values().length);
        for (PersonnelRole actor : PersonnelRole.values()) {
            for (PersonnelRole target : PersonnelRole.values()) {
                boolean expected = actor == PersonnelRole.SUPER_ADMIN || actor == PersonnelRole.ADMIN && target != PersonnelRole.SUPER_ADMIN;
                assertEquals(expected, actor.mayManage(target), actor + " -> " + target);
            }
        }
        for (String invalid : new String[]{"member", "MEMBER", "admin", "", null})
            assertEquals("ROLE_INVALID", assertThrows(ApiException.class, () -> PersonnelRole.parse(invalid)).code());
    }
    @Test void engineeringLeadIsBusinessRoleEquivalentToProjectManager() {
        assertFalse(PersonnelRole.ENGINEERING_LEAD.privileged());
        assertFalse(PersonnelRole.ENGINEERING_LEAD.management());
        assertTrue(PersonnelRole.ENGINEERING_LEAD.projectManager());
        assertTrue(PersonnelRole.PROJECT_MANAGER.projectManager());
        assertFalse(PersonnelRole.DESIGNER.projectManager());
        assertTrue(PersonnelRole.isProjectManager("ENGINEERING_LEAD"));
        assertTrue(PersonnelRole.isProjectManager("PROJECT_MANAGER"));
        assertFalse(PersonnelRole.isProjectManager("ADMIN"));
    }
    @Test void transientInviteDeliveryNeverLeaksThroughDefaultToString() {
        var invite = new PersonnelService.IssuedInvite("id", "wechat", "123456", java.time.Instant.EPOCH, "separate delivery");
        assertFalse(invite.toString().contains("123456"));
    }
    @Test void inviteCodeRetriesWhenSixDigitHashAlreadyExists() {
        var jdbc = org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class);
        org.mockito.Mockito.when(jdbc.queryForObject(org.mockito.ArgumentMatchers.eq("SELECT COUNT(*) FROM p0_identity_invites WHERE token_hash=?"),
                org.mockito.ArgumentMatchers.eq(Long.class), org.mockito.ArgumentMatchers.anyString())).thenReturn(1L, 0L);
        assertTrue(InviteService.uniqueCode(jdbc).matches("[0-9]{6}"));
        org.mockito.Mockito.verify(jdbc, org.mockito.Mockito.times(2)).queryForObject(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(Long.class), org.mockito.ArgumentMatchers.anyString());
    }
}
