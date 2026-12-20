#include <linux/module.h>
#include <linux/kernel.h>
#include <linux/version.h>

#include "ss/policydb.h"
#include "ss/services.h"
#include "include/security.h"

/*
 * Repair selinux_state fields dirtied by credpunch's unaligned GL_PERM write
 * (an 8-byte pointer write at selinux_state+1, plus __rb_change_child at +8):
 *   +1 enforcing=0, +2 checkreqprot=0x50 (80), +3 initialized, +4..+9 policycap[6],
 *   +0xa android_netlink_route, +0xb android_netlink_getneigh (all from pointer bytes).
 * Recompute exactly what the kernel's security_load_policycaps() does, from policydb:
 *   policycap[i] = ebitmap_get_bit(&ss->policydb.policycaps, i), i in 0..5
 *   android_netlink_route/getneigh from policydb ints
 *   checkreqprot = 0 (CONFIG_SECURITY_SELINUX_CHECKREQPROT_VALUE=0)
 *   initialized = 1
 * Enforcing is NOT set here; the user then writes 1 to /sys/fs/selinux/enforce.
 */
static int __init k40fix_init(void)
{
    int i;
    struct policydb *p;
    unsigned long mask = 0;

    if (!selinux_state.ss) {
        pr_err("k40fix: selinux_state.ss is NULL, abort\n");
        return -EINVAL;
    }
    p = &selinux_state.ss->policydb;

    pr_info("k40fix: before: enforcing=%d checkreqprot=%d initialized=%d pc=%d,%d,%d,%d,%d,%d nl_route=%d nl_getneigh=%d\n",
            selinux_state.enforcing, selinux_state.checkreqprot, selinux_state.initialized,
            selinux_state.policycap[0], selinux_state.policycap[1], selinux_state.policycap[2],
            selinux_state.policycap[3], selinux_state.policycap[4], selinux_state.policycap[5],
            selinux_state.android_netlink_route, selinux_state.android_netlink_getneigh);

    for (i = 0; i < 6; i++) {
        selinux_state.policycap[i] = ebitmap_get_bit(&p->policycaps, i) ? 1 : 0;
        mask |= (unsigned long)(selinux_state.policycap[i] ? 1 : 0) << i;
    }
    selinux_state.android_netlink_route = p->android_netlink_route ? 1 : 0;
    selinux_state.android_netlink_getneigh = p->android_netlink_getneigh ? 1 : 0;
    selinux_state.checkreqprot = 0;
    selinux_state.initialized = 1;

    pr_info("k40fix: after: checkreqprot=%d initialized=%d policycap_mask=0x%lx nl_route=%d nl_getneigh=%d enforcing=%d\n",
            selinux_state.checkreqprot, selinux_state.initialized, mask,
            selinux_state.android_netlink_route, selinux_state.android_netlink_getneigh,
            selinux_state.enforcing);
    return 0;
}

static void __exit k40fix_exit(void) {}

module_init(k40fix_init);
module_exit(k40fix_exit);
MODULE_LICENSE("GPL");
