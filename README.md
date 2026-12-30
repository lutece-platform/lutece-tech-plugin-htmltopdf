# plugin-htmltopdf


## Images, style sheets and fonts of a PDF

The server reads the resources of the HTML document while it makes the PDF. It reads only:

* `data:` addresses;
* the files of the webapp, which is what a relative address gives;
* the `http` and `https` addresses of the site.

The addresses of the site come from its configuration: `lutece.base.url`, `lutece.prod.url`, `lutece.admin.prod.url`, and the `virtualHost.<key>.baseUrl` of each key of `virtualHostKeys`.

The address of the request is accepted too when its host is the one of a configured address, or is in `lutece.security.allowedHosts`, and when its port is 80 for `http`, 443 for `https`, the port of a configured address, or the port on which the server received the request. Any other port must be written in `lutece.security.allowedHosts` as `host:port`.

`lutece.security.allowedHosts` is only used to recognize the host of the request. Adding the host of another site or of an image server to it does not make its images readable.

Any other resource is skipped, with a warning in the log, and the PDF is made without it. **On a site without any of these properties, the images written with an absolute address are not in the PDF: set `lutece.prod.url` and `lutece.admin.prod.url`.**

A redirection is not followed: the address must answer with the image itself.

| Property | Default | Use |
|---|---|---|
| `htmltopdf.resource.connectTimeout` | 5000 | time limit of the connection, in milliseconds |
| `htmltopdf.resource.readTimeout` | 10000 | longest wait without receiving data, in milliseconds: several slow resources add up |

A value that is not a positive number gives the default.
