ServerProxy
===========

ServerProxy is an Android library to provide easy to use classes to create local server proxies. The following classes exist:

**ServerProxy**: abstract class which creates a socket and has methods to get a url to reference it.
- start: Start the proxy listening for requests
- stop: Stop the proxy listening for requests
- getPublicAddress: Get a url good for being passed to another device on the same LAN

**FileProxy**: Streams whichever file is referenced in the url. Can handle partial requests.

**WebProxy**: Proxies HTTP/HTTPS requests to another server.
