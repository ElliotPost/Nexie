# Nexie changelog

## V4.3: Alan Becker-style animation, poses, more play
- Motion rebuilt like hand-animated stick figures: every joint is a spring, so he anticipates, overshoots and settles; forearms and shins whip with follow-through.
- Running has real weight: he builds speed, leans in, pumps bent arms, kicks up dust, and skids to a stop.
- New play animations: backflips and frontflips, cartwheels, high kicks, shadow boxing, swinging a diamond sword with a blade trail, mining a diamond ore block with a pickaxe, push-ups with a counter, three-ball juggling, and handstands.
- Double-tap him to open the pose menu: Hero (with cape), Karate, Flex, Salute, Dramatic, Dab, Thinker, Sit, Lie down. He holds the pose, even between tasks, until you pick Default.

## V4.2: Physics and ouch
- Nexie is now a real ragdoll (Verlet physics). Every joint has weight and momentum.
- Pick him up by the scruff of the neck and he dangles and swings from your finger.
- Fling him: he flies, tumbles, bounces off the floor and walls, and slides to a stop.
- Hurt reactions: medium hits get a quick "Ow!"; hard hits get dizzy stars, a band-aid, a limp, and he lies there stunned before getting back up. Keep throwing him and he gets grumpy.

## V4.1: Touch fix
- Fixed: the screen could not be tapped while Nexie was on it. His full-screen canvas, the tap area around him, the Stop pill and the Allow/Deny popup are now trusted accessibility overlays, which Android never blocks touches through. Only the text boxes (mini box and panel) still use "Display over other apps".

## V4: Nexie the stick figure
- Nexie is now a little orange stick figure (hollow ring head, thick rounded limbs) instead of a floating moon icon.
- He walks and runs along the bottom of your screen, jumps, waves, dances, sits, stretches, bounces a ball, falls asleep after a while.
- He checks the time on a pixel-art Minecraft clock (sun and moon move with the real time) and shows the time.
- He watches what you do: looks where you tapped, looks over when you scroll, jumps when you switch apps. (Local only: he gets the position of a tap, never screen content.)
- Pick him up by dragging; he dangles, then falls and lands.
- Tap him to open a mini hovering box: type, tap 🎤, or tap a ⚡ shortcut. ☰ opens the full panel.
- He acts out each task: jumps to press, brings out a ladder for high buttons and climbs it, types on a tiny laptop, searches with a magnifying glass, pulls a lever to open apps, checks the clock while waiting, holds up a "?" when he needs your OK, and celebrates (or shrugs) when done.
- Task animations: Off / Normal / Fast. Roaming can be switched off in Settings.
- New stick-figure logo and launcher icon.

## V3: Voice, internet, automation
Own web search, voice in and out, scheduled tasks, notification reading and replying, task history and replay, shortcuts, brightness / silent / Do Not Disturb / contacts / links, Permissions tab with Huawei keep-alive shortcut, fixed signing key and GitHub release workflow. Default model gemini-3.5-flash-lite.

## V2: The floating app
Named Nexie, system prompt and personality, floating bubble and panel over other apps, working pill with Stop, several actions per turn, setup checklist.

## V1: The base agent
Gemini-powered accessibility agent (look, decide, act), device stats dashboard, encrypted API key, confirmations and a Stop button.
