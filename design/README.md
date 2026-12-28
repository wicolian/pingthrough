# The look

A code travels from the phone to your server in a yellow capsule, through a glass tube. Every screen shows where it is.

![Six screens: connect, allow texts, it got through, home, paused, home at night](screens.png)

- **Sky** `#8ac6e2`, night `#091b3c`, paused `#bdc7ce`. **Ink** `#0b1a2b`. **Capsule yellow** `#ffc21a`: the button on night and paused.
- **Type:** Onest (SIL Open Font License). Headline 38 px (34 at home), weight 650. The arrived code 94 px. Body 17 px.
- **One sentence** says what is true now, one main button names its action, and everything rare is behind the icon at the top.
- `pictures/` are rendered by `tube.py`. `screens.py` and `screens.css` hold every size.

## The hub screens

![Home, a question, an alarm, the authenticator import, its result, and who may ring](hub.png)

`hub.py` and `hub.css` hold every size. `python3 hub.py hub.html` writes them as one page.

- **Home** says one thing: the most urgent true sentence. An alarm wins over a question, a question over "Paused", and "All quiet" comes last.
- **A question** is the capsule waiting at the closed ring. The button names the action ("Yes, pay ₹500"), No is as large, and nothing is chosen in advance. "No answer means no."
- **An alarm** is the only red screen (`#ee4a2f`, text `#160503` and `#2b0f0a`, capsule `#fff4ea`). It rings until someone takes it.
- **The authenticator import** takes screenshots, a shared picture, the camera or a pasted picture. It ends with the number of accounts and an offer to delete the screenshots.
- **Who may ring** has three words: Always, Daytime, Silent. Senders have names, never topic ids.

## Night and motion

Every picture has a night twin: `NAME-night.jpg` (`night.jpg` is the twin of `on.jpg`). `motion/day-00.webp` to `day-23.webp` and `night-00` to `night-23` show the capsule on its way through the tube, 585 x 720, same camera as `on.jpg`. Frame i has it at .18 + .84 * i / 23 of the path. Play it in about 700 ms, easing out. When the system asks for less motion, show the last picture only.
