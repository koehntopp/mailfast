# 23. Show PDFs in the app, read by a separate process

Status: accepted, 2026-12-23. Origin: asked for by the owner; the method was chosen while building.

## Context

A tap on a PDF used to hand it to another app. Anyone can send a PDF, and PDF readers have a long record of holes. A preview is drawn without a tap, so
a malicious file would only need its message to be opened.

## Decision

Below its text, the message shows the top of the first page. Other attachments stand there too; the owner asked for that, having first seen them above the text. A tap opens the whole file in the app, with zoom, search and text selection.

Both use Google's `androidx.pdf`. It reads the file in an isolated process, which has no network, no files and no key to the mail. `App.onCreate` stops early in
that process, because it could not open the database there.

PDFs up to 2 MB in the 20 newest inbox messages are fetched ahead, but not on a metered connection. Larger ones wait for a tap. Files and previews are kept for 30 days, or
until Android needs the space.

## Rejected

- Scrolling the whole PDF inside the message: two things would scroll at once, and the text would be buried.
- Android's `PdfRenderer` for the preview: it was the first plan. Used directly, it reads the file inside the app, next to the key.
- PDF.js in a web view: large, and needs scripts, which [ADR 9](0009-showing-html-mail.md) keeps off.
- Google Docs' viewer: it would send private files to Google.

## Consequences

The library is a beta (1.0.0-beta01), and its viewer for Compose is marked experimental. An update may break the build. It adds 1.4 MB to the app.

It needs Android 12 with later updates. Older phones hand PDFs to another app, as before. "Open in another app" is always there, for printing and saving.

Forms cannot be filled in.

## Look at this again when

The library leaves beta, or people want to fill in or sign forms.
