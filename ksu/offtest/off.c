#include <linux/sched.h>
#include <linux/cred.h>
#include <linux/seccomp.h>
#include <linux/fs_struct.h>
#include <linux/fdtable.h>
#include <linux/nsproxy.h>
#include <linux/signal.h>
#include <linux/audit.h>
#include <linux/sched/task.h>
#include <linux/sched/mm.h>
#include "/root/k40adapt/munch-s-oss/security/selinux/ss/policydb.h"
#include "/root/k40adapt/munch-s-oss/security/selinux/ss/services.h"
#include "/root/k40adapt/munch-s-oss/security/selinux/include/security.h"
#define P(f) __attribute__((used)) unsigned long off_##f = offsetof(struct task_struct, f);
P(cred) P(real_cred) P(comm) P(fs) P(files) P(nsproxy) P(signal) P(sighand) P(seccomp) P(pid) P(tgid) P(mm) P(group_leader) P(flags) P(audit_context) P(parent) P(thread_pid)
__attribute__((used)) unsigned long sz_task = sizeof(struct task_struct);
__attribute__((used)) unsigned long off_cred_security = offsetof(struct cred, security);
__attribute__((used)) unsigned long sz_cred = sizeof(struct cred);
__attribute__((used)) unsigned long off_policydb_symtab = offsetof(struct policydb, symtab);
__attribute__((used)) unsigned long sz_policydb = sizeof(struct policydb);
__attribute__((used)) unsigned long off_ss_policydb = offsetof(struct selinux_ss, policydb);
__attribute__((used)) unsigned long off_ss_rwlock = offsetof(struct selinux_ss, policy_rwlock);
__attribute__((used)) unsigned long off_ss_granting = offsetof(struct selinux_ss, latest_granting);
__attribute__((used)) unsigned long sz_selinux_state = sizeof(struct selinux_state);
__attribute__((used)) unsigned long off_state_ss = offsetof(struct selinux_state, ss);
__attribute__((used)) unsigned long off_state_avc = offsetof(struct selinux_state, avc);
__attribute__((used)) unsigned long off_seccomp_mode = offsetof(struct seccomp, mode);
__attribute__((used)) unsigned long off_seccomp_filter = offsetof(struct seccomp, filter);
