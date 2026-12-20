#include <linux/module.h>
#include <linux/kernel.h>
#include <linux/kthread.h>
#include <linux/delay.h>
#include <linux/fs.h>
#include <linux/uaccess.h>
#include <linux/netdevice.h>
#include <linux/jiffies.h>
#include <linux/version.h>

static struct task_struct *beat_task;
static struct file *g_f;
static loff_t g_pos;
static unsigned long seq;
static const char *LOGP = "/data/local/tmp/k40beat.log";

static void blog(const char *s)
{
	mm_segment_t oldfs;
	ssize_t n;
	if (!s) return;
	if (IS_ERR_OR_NULL(g_f)) return;
	oldfs = get_fs();
	set_fs(KERNEL_DS);
#if LINUX_VERSION_CODE >= KERNEL_VERSION(4, 14, 0)
	n = kernel_write(g_f, s, strlen(s), &g_pos);
#else
	n = vfs_write(g_f, s, strlen(s), &g_pos);
#endif
	set_fs(oldfs);
	if (n < 0) { pr_info("k40beat: write err %zd\n", n); }
	else { vfs_fsync(g_f, 0); }
}

static int beat_fn(void *data)
{
	char buf[256];
	struct net_device *dev;
	u64 rx = 0, tx = 0;
	int run = -1, car = -1, oper = -1, fl = 0;
	struct rtnl_link_stats64 st;
	while (!kthread_should_stop()) {
		dev = dev_get_by_name(&init_net, "wlan0");
		if (dev) {
			memset(&st, 0, sizeof(st));
			dev_get_stats(dev, &st);
			rx = st.rx_packets; tx = st.tx_packets;
			run = netif_running(dev);
			car = netif_carrier_ok(dev);
			oper = dev->operstate;
			fl = dev->flags;
			dev_put(dev);
		}
		snprintf(buf, sizeof(buf),
			 "beat seq=%lu j=%llu rx=%llu tx=%llu run=%d carrier=%d oper=%d flags=0x%x\n",
			 seq++, (unsigned long long)jiffies, (unsigned long long)rx,
			 (unsigned long long)tx, run, car, oper, fl);
		blog(buf);
		msleep(2000);
	}
	return 0;
}

static int __init beat_init(void)
{
	g_f = filp_open(LOGP, O_WRONLY | O_CREAT | O_APPEND, 0644);
	if (IS_ERR(g_f)) { pr_info("k40beat: open fail %ld\n", PTR_ERR(g_f)); return PTR_ERR(g_f); }
	blog("beat2 module init (held fd)\n");
	beat_task = kthread_run(beat_fn, NULL, "k40beat");
	if (IS_ERR(beat_task)) return PTR_ERR(beat_task);
	return 0;
}

static void __exit beat_exit(void)
{
	if (beat_task) kthread_stop(beat_task);
	blog("beat2 module exit\n");
	if (!IS_ERR_OR_NULL(g_f)) filp_close(g_f, NULL);
}

module_init(beat_init);
module_exit(beat_exit);
MODULE_LICENSE("GPL");
