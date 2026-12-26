[x] fix not being able to copy text in pane
[x] fix the pastebin menu as selecting the default should allow you to change url in menu and not having to go to the
bottom to change. also ensure all urls are active. for example i think 0x0.st is dead.
[x] fix splits as clicking between panes also toggles the keyboard, and see screenshot from https://pste.us/raw/0tvvFkjB
[x] also need to fix this issue: https://pste.us/raw/yb1RTeAQ(screenshot)
[x] fix the proxmox token not persisting as it keeps getting reverted to old password
[x] fix issue number 18
[x] see if issue 17 is possible and implement if it is (not possible yet: the SSH library, JSch, has no ML-DSA keys or signatures; tracked in TODO.AI.md)
[x] fix mouse cursor so it adheres to accessibility rules.

[x] fix Settings>Sync not opening working
[x] read debug log for issues: https://pste.us/raw/7TA3KEkj and fix
[x] fix the hypervisor setup as changing the hypervisor type should change the required fields, ports, user/pass type, etc. for example changing type from proxmox to qemu/libvirt should change port tp 22, username, password/ssh key, etc
[x] ok, we have an issue with the container updating as they are all failing to update due to a healthcheck issue and a no tty issue as well: the output does not show the actual error, and for docker stacks ensure we use composemgr if installed, we need to ensure PATH is set to include /usr/local/bin and ~/.local/bin along with usual /bin,/sbin,/usr/bin,/usr/sbin,etc
[x] fix the renewal notifications not working.
[x] fix past due items as there is no way to mark it as renewed or canceled
[x] fix/add renewed to the VPS and Domain trackers
[x] fix the VPS and domain tracking UI/UX
[x] allow multi select and allow to cancel/renew 
[x] fix the host output block in cluster commands to show everything.
[x] fix the logout bug(exit hang from ssh/mosh).
[x] fix sync errors and deduplicate/merge(newest wins).
[x] fix group renaming bugs.
[x] fix main thread and slow actions.
[x] fix keyboard resizing/toggle ui issues(IE: vim/nvim breaks)
[ ] there are other bugs that also must be fixed, but will require code tracing.
[x] terminal text selection cannot go past the visible screen: dragging a selection handle to the top or bottom edge does not scroll into the scrollback (issue #15 follow-up).

# do not implement these as i am unsure about the items below, just thinking but...
[ ] remove the cloud vm hosts from the the items as the change below would now end up creating duplicates.
[ ] might change my mind and move SSH ONLY cloud(not hypervisors) VMs to the hosts and only leave vm control and not connection. so maybe in hosts we can set th4 group as {name}@{provider}, as this would keep them separated and organized. 
