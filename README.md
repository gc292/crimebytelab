# CXX TechArena Esports / NewBurger / CrimeByteLab Project Read Me

*(DELETE ALL INSTRUCTION LINES, like this one, AFTER COMPLETING THEM.)*

*(Replace CXX with your group identifier and keep only your scenario name.)*

## Contents

This repository contains documentation and source code for the *Network and Computer Security (SIRS)* project.

See [REPORT](REPORT.md) for design and prototype descriptions.  
This README explains how to install, run, and demonstrate the prototype.

*(adapt all of the following to your project)*

## Installation

To see the project in action, it is necessary to setup a virtual environment, with <N> networks and <M> machines.

*(Link to same technology diagram as shown in report.)*

*(Provide instructions to create the virtual machines and networks.)*

For each machine, there is an initialization script with the machine name, with prefix `init-` and suffix `.sh`, that installs all the necessary packages and makes all required configurations in the clean image.

*(For each machine, specify where to run the configuration script and any required parameters. Repeat as needed.)*

### <Machine 1>

Access the terminal in machine 1.
Use Git to obtain a copy of all the scripts and code.

```sh
$ git clone https://github.com/tecnico-sec/cxx...
```

Run the configuration script.

```sh
$ ./init-<machine1>.sh
```

Confirm that the option ... was enabled, with the command:

```sh
$ ...
```

### <Machine 2>

...

## Run

*(Provide commands to start the services in the required order.)*

In machine 1:

```sh
$ ...
```

In machine 2:

```sh
$ ...
```

## Demonstration

Now that all the networks and machines are up and running, the demonstration starts with ...

*(Describe steps to show the project in action.)*

*(Highlight the security mechanisms; add outputs or screenshots when relevant.)*

```sh
$ ./demo-command
```

## Additional Information

### Versioning

This project uses [SemVer](http://semver.org/) for versioning.  

### License

This project is licensed under the MIT License - see the [LICENSE.txt](LICENSE.txt) for details.

*(switch to another license, or no license, as you see fit)*

----
END OF README
