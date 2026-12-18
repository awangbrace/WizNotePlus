#ifndef WIZPRIVATECA_H
#define WIZPRIVATECA_H

// Self-signed certificate of the self-hosted WizNote server (120.26.116.164:9005).
// It is added to the default QSslConfiguration so that login and sync work on
// Linux, Windows and macOS without disabling TLS verification globally.
// To rotate the certificate without rebuilding, put the new PEM at
// ~/.wiznote/private-ca.pem (loaded in addition to this embedded certificate).
static const char WIZ_PRIVATE_SERVER_CA_PEM[] = R"WIZCA(
-----BEGIN CERTIFICATE-----
MIIDSDCCAjCgAwIBAgIUfJYBj21gOOqNixMKqdsz0WFF79cwDQYJKoZIhvcNAQEL
BQAwGTEXMBUGA1UEAwwOMTIwLjI2LjExNi4xNjQwHhcNMjYxMjE4MDIyNzE1WhcN
MjcxMjE4MDIyNzE1WjAZMRcwFQYDVQQDDA4xMjAuMjYuMTE2LjE2NDCCASIwDQYJ
KoZIhvcNAQEBBQADggEPADCCAQoCggEBAMXDSFodBAv6IvOxcA6h0w2pP90r9MLT
ON9F8J71DnP/jb8zMZtrqj9PTChXvjGmX7+4mW56wLc3YZNvxEC+XT8LD2EXMShd
yRkiFao+aNs8iPmZ9dSuJsMa0AvFC2GhuRhCxixVGzlq9j1vQ5kJrAjgtZu34FI3
VhUIBFsXTggh6lyZTeZEXIIs4jckqGB+Ziz26MCFjOgg7a0aDrZ2G+g0jBKwK8Ok
r5ZUcjuU3QTj6GxgHOpeJumgJwBEzDRGExyM4qV3n8sHPSCcvgSbilOa1pEl3CV3
SrP3WjBvlIgRznsDGIYU5+zV8dVBSugMHyNpFaVm3d0ZBEF9lnYybDcCAwEAAaOB
hzCBhDAdBgNVHQ4EFgQUjJn1Ds7jS/JZK4l72ZvVERUcoJgwHwYDVR0jBBgwFoAU
jJn1Ds7jS/JZK4l72ZvVERUcoJgwDwYDVR0RBAgwBocEeBp0pDAMBgNVHRMBAf8E
AjAAMA4GA1UdDwEB/wQEAwIFoDATBgNVHSUEDDAKBggrBgEFBQcDATANBgkqhkiG
9w0BAQsFAAOCAQEAShDPpA8uLNsmMXs3xGCbDGPhAEIOAoQpNOPyR6ccAVQUdd8Z
qdgw/ZW4WC0FMkK7Yt/eUisMCG8xEZeWC79Y8eLCjnP7EQEGV+PTVH6453LbGSBH
RKFERmcHdpdM5cxKDxSxKfL3pgK8OYrFWXOU0WBo4F7QigW6QLd4VYk/N3+jZYC6
ujEZivm5pOCGFoypJ5db1h3kzc0HwkDgAPjEN+dbSykhUnUaqBgdItv2e/QwpPdN
MW9qH7xBpqTDrON68xMA5I1zLwx1pA+wa9jqrZI7R4UWpjjQG/8TH+UEQaBfUJMs
Rrh9T6khnb2OOPgrRsOCAVmgJl/Dok+0OANgRA==
-----END CERTIFICATE-----
)WIZCA";

#endif // WIZPRIVATECA_H
