[ ] add API support(namecheap,cloudflare,godaddy,etc) for automatic domain registration info: Domain Tracker (same format as imported), research.
[ ] add API support(ssdnode,racknerd,ovhcloud,hosteons,hivelocity,OCI,etc) for automatic VPS servers: VPS Tracker(same format as imported), research.

# do not implement these as i am unsure about the items below, just thinking but...
[ ] remove the cloud vm hosts from the the items as the change below would now end up creating duplicates.
[ ] might change my mind and move SSH ONLY cloud(not hypervisors) VMs to the hosts and only leave vm control and not connection. so maybe in hosts we can set th4 group as {name}@{provider}, as this would keep them separated and organized. 
