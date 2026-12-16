# Epidemiology

The game's other half is public health: watching an epidemic you can only
partly see, and deciding what to do about it with a limited budget.

## S, I and R

Kermack and McKendrick's 1927 model splits a population into the
**susceptible**, the **infected**, and the **recovered** (or removed). Its
central result is the threshold: an infection spreads only if each case
makes more than one new case on average. Hosts here are S, I or R, and
the census counts them, but nothing is solved as an equation. Each robot
and virus is simulated one by one, so contact, recovery, waning immunity
and latency come from what individuals do. Each world's numbers (contact,
recovery, virus lifetime) shape the epidemic, and a [sweep](../environments.md#sweeps)
finds where a world tips.

## Surveillance

A real health agency never sees the true number of cases. It sees tests:
a sample of people, with results that arrive days later. The
[monitoring centre](../monitor.md) works only from samples like that. Each
robot has a small chance of being tested each round, results come back
late, and the estimate is a moving average over recent results. The
page draws the estimate beside the truth, so you can see how far behind
and how noisy it is.

**Deep scans** are like testing for latent infection. Routine samples
miss a provirus, while a deep scan finds sleepers but costs the robots it
takes apart. **Random audits** count a whole world now and then, to
check the samples against the truth.

## Behaviour that responds

People keep apart more when they hear things are bad, and less once
they're tired of it. Weitz, Park, Eksin and Dushoff modelled this as
contact that falls with recent deaths, and showed it turns a single
epidemic peak into plateaus, shoulders and oscillations. Adding fatigue
helps explain why people relaxed before the numbers did (PNAS, 2020;
[doi:10.1073/pnas.2009911117](https://doi.org/10.1073/pnas.2009911117)).

[Awareness](../monitor.md#awareness-and-deep-scans) here works the same
way. Contact is cut by `1 - 1/(1 + (p/threshold)^k)` as reported
prevalence `p` rises, and fatigue slowly raises the threshold. Because
the reports are late, it can overshoot and swing.

## Leaky vaccines

A vaccine can block infection, or only stop disease. Read et al. showed
that vaccinating chickens against Marek's disease, which keeps them alive
but doesn't stop the virus copying or spreading, lets strains too lethal
to persist on their own keep transmitting (PLoS Biology, 2015;
[doi:10.1371/journal.pbio.1002198](https://doi.org/10.1371/journal.pbio.1002198)).
A [leaky patch](../evolution.md#the-red-queen-and-leaky-patches) here is
the same thing: the robot survives, but the virus still gets in and copies
itself.

## Virulence and cycle theft

The classic trade-off (Anderson and May, 1982) is that a pathogen that
takes more from its host makes more copies but may kill the host before
it can spread. Virulence evolves to balance the two.
[Cycle theft](../evolution.md#cycle-theft) makes that trade-off concrete
for a computer virus. An infected robot's virus takes a share of the
robot's CPU, the stolen steps make virions, and the robot still pays for
them. Longer viruses can steal more, and a virus's length is free to
evolve as it picks up host bytes, so greed can be selected for or against.

## Forecasting

Ensemble forecasting runs a model many times with different luck, then
looks at the spread as well as the mean. [Five futures](../environments.md#five-futures)
does this for a world: if the futures agree, the world's course is
settled; if they scatter, small chances decide it.
