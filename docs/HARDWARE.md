# Hardware

The glasses are an ESP32 dev board in a small case worn at the temple of a pair
of sunglasses, driving two tiny vibration motors. No screen, no camera, no Wi-Fi —
the phone does all the sensing.

## Parts list

| Qty | Part | Notes |
|---|---|---|
| 1 | ESP32 Dev Module (WROOM-32, 30 or 38 pin) | The usual cheap dev board |
| 2 | Vibration motors, 3 V coin or bar type | One for each side of the head |
| 2 | 2N2222 NPN transistor | The ESP32 pin cannot drive a motor directly |
| 2 | 1 kΩ resistor | Base resistor, one per transistor |
| 2 | 10 kΩ resistor | Pull-down on the base, stops buzzing at boot |
| 2 | 1N4007 diode | Flyback diode across each motor |
| 1 | 3.7 V LiPo cell + charger/boost, or a 5 V power bank | Powers the ESP32 and the motors |
| 1 | Small switch | So the wearer can turn it off |
| — | Sunglasses, wire, heat-shrink, small case | Mounting |

A 3 V coin motor draws roughly 60–100 mA and starts around 2.5 V. Two motors
together are fine on a dev board's 3.3 V regulator, but a separate supply is the
safer choice for a build worn all day.

## Wiring

```
                  ESP32
        GPIO 26 ──[1k]── base  2N2222 #1   collector ── LEFT motor (−)
        GPIO 27 ──[1k]── base  2N2222 #2   collector ── RIGHT motor (−)

        each base ──[10k]── GND                (pull-down)
        each transistor emitter ── GND          (common ground)
        LEFT motor (+)  ── 3.3 V
        RIGHT motor (+) ── 3.3 V
        1N4007 across each motor, stripe (cathode) to the + side
```

What each part is for:

- **Transistor.** An ESP32 pin can supply about 12 mA. The motor needs ten times
  that. The 2N2222 acts as a switch; the ESP32 only drives its base.
- **1 kΩ base resistor.** Limits the base current so the pin is not overloaded.
- **10 kΩ pull-down.** Holds the base low while the ESP32 boots and its pins
  float. Without it, one or both motors can buzz for a moment on power-up, which
  the wearer would feel as a false warning.
- **1N4007.** A motor is a coil: when the transistor switches off, the coil
  pushes a voltage spike back. The diode gives that spike somewhere to go and
  protects the transistor.
- **Common ground.** The motor supply ground and the ESP32 ground must be joined,
  or the transistors have no return path and nothing buzzes.

Pins 26 and 27 are fixed in the firmware. If you change them, change
`LEFT_MOTOR_PIN` and `RIGHT_MOTOR_PIN` at the top of `SafeStep_BLE.ino` and
nothing else.

## Mounting on the glasses

- Left motor against the left temple, right motor against the right temple, both
  pressing lightly on the skin just in front of the ear. That spot feels a buzz
  clearly without being painful.
- Keep the wires behind the ear and down the back of the neck to the case; a wire
  brushing the cheek is distracting and feels like a false warning.
- The electronics case sits at the back of the head or clipped to the collar.
  Nothing should rest on the nose or the ears' top, because the wearer may also be
  wearing a hearing aid or a cap.
- After mounting, run the app's **test pattern** for each side and check both
  motors are equally easy to feel. If one side is weaker, move it slightly, do not
  just turn the volume up in code.

## Flashing the firmware

1. Arduino IDE → *Tools → Manage Libraries…* → search **NimBLE** → install
   **NimBLE-Arduino** by h2zero. Do **not** use the older "ESP32 BLE Arduino"
   library; the sketch is written for NimBLE.
2. Open `firmware/SafeStep_BLE/SafeStep_BLE.ino`. Keep the folder name
   `SafeStep_BLE` — Arduino requires the folder name to match the file name.
3. Board: **ESP32 Dev Module**. Upload speed 921600 (fall back to 115200 if the
   upload fails). Select the COM/tty port that appears when you plug the board in.
4. Upload, then open Serial Monitor at **115200 baud**.

A healthy start looks like this:

```
==========================================
 SafeStep BLE controller starting...
==========================================
[ble] advertising as "SafeStep"
[ble] waiting for the phone app to connect...
```

Both motors buzz once for 0.2 s right after reset. That is the self-test: if you
feel it, the board, the wiring and the motors are alive. If nothing buzzes, check
the ground and the transistor orientation before touching the code.

When the phone connects you will see `[ble] phone connected`, and when it
disconnects, `[ble] phone disconnected`.

## Power and battery

- The ESP32 draws about 40–80 mA while advertising and connected. A 1000 mAh
  cell gives most of a day.
- Motors add current only while buzzing, in short bursts. That is small on
  average but a sudden draw, so keep the motor supply separate from the ESP32's
  3.3 V regulator if you see the board resetting when both motors run.
- If the board resets when buzzing, add a 100 µF capacitor across the motor
  supply and a 0.1 µF ceramic near the ESP32.
- The wearer should hear or feel nothing when the glasses are off. The switch
  cuts the motor supply, not just the ESP32.

## What the hardware deliberately does not have

- **No camera on the glasses.** Camera frames go to the phone; the glasses only
  buzz. This keeps the glasses small, cheap and low-power, and means no images
  ever leave the phone.
- **No Wi-Fi.** An earlier version used Wi-Fi and HTTP, which needed a hotspot
  and drained the battery. Bluetooth Low Energy is enough for the tiny commands
  the glasses receive.
- **No charging port on the glasses themselves** in the current build; the cell
  is charged outside the case.

## Testing the hardware on its own

Without the phone app you can still prove the whole chain works. In the Arduino
IDE, open Serial Monitor and type into the phone-side app's test button, or use
any BLE terminal app (nRF Connect, LightBlue) and write this text to the RX
characteristic:

```
CMD:O:1:2000
```

The text goes in as ASCII. Both motors should play the "plain obstacle" rhythm:
three medium pulses. Then try `CMD:G:2:2000` for one long pulse (safe to cross)
and `CMD:X:3:2000` for the red-light rhythm. If those three feel different, the
hardware is done and everything else is software.

See [`PROTOCOL.md`](PROTOCOL.md) for every code and rhythm.
