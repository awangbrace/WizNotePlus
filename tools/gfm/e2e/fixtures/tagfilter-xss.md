# Tagfilter and XSS

<script>window.__xss = 1;</script>

<iframe src="about:blank"></iframe>

<img src=x onerror=alert(1)>

<img src=x onerror="window.__xss = 2">

[js link](javascript:alert(1))

<a href="javascript:alert(1)">raw js link</a>

<title>blocked title</title>

<textarea>blocked textarea</textarea>

<plaintext>blocked plaintext</plaintext>

<strong>allowed strong</strong>
