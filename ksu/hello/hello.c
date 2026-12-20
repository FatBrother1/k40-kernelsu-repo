#include <linux/module.h>
#include <linux/kernel.h>
static int __init h_init(void){ pr_info("hello-k40: init\n"); return 0; }
static void __exit h_exit(void){ pr_info("hello-k40: exit\n"); }
module_init(h_init);
module_exit(h_exit);
MODULE_LICENSE("GPL");
MODULE_DESCRIPTION("k40 loader path test");
