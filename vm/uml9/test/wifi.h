// Only for vm/armguest/test/build.py under an offline system VM.
#define SSID_HEX "546573745669727475616c"
#define PSK_HEX "885f954d7fa63336d9785cfb4c87c5b8246bbfe38560dc5567b4d5989354c1cc"

static int data_fd(int listener, int ctl, const char *request) {
    char buf[80];
    if (write(ctl, request, 2) != 2) return -1;
    int fd = accept(listener, NULL, NULL);
    if (fd < 0 || line(fd, buf, sizeof(buf)) || strcmp(buf, TOKEN " DATA")) return -1;
    return fd;
}

static int test_wifi(int listener, int ctl) {
    char buf[1024];
    CHECK(line(ctl, buf, sizeof(buf)) == 0 && !strcmp(buf, TOKEN " CTL"));
    puts("TEST_CTL");
    CHECK(line(ctl, buf, sizeof(buf)) == 0 && !strcmp(buf, "DRIVER"));
    CHECK(line(ctl, buf, sizeof(buf)) == 0 && !strcmp(buf, "WLAN"));
    puts("TEST_WLAN");
    CHECK(write(ctl, "SCAN\n", 5) == 5);
    int found = 0;
    for (;;) {
        CHECK(line(ctl, buf, sizeof(buf)) == 0);
        if (!strcmp(buf, "SCANNED")) break;
        CHECK(!strncmp(buf, "AP ", 3));
        if (!strncmp(buf, "AP " SSID_HEX " ", sizeof("AP " SSID_HEX " ") - 1) &&
                strstr(buf, " 2437 WPA2")) found = 1;
    }
    CHECK(found);
    puts("TEST_SCAN");
    static const char login[] = SSID_HEX " " PSK_HEX "\n";
    CHECK(write(ctl, login, sizeof(login)-1) == sizeof(login)-1);
    CHECK(line(ctl, buf, sizeof(buf)) == 0);
    if (strcmp(buf, "READY")) {
        fprintf(stderr,"Unexpected station status: %.64s\n",buf);
        return 1;
    }
    puts("TEST_READY");
    int stats = data_fd(listener, ctl, "S\n");
    CHECK(stats >= 0 && !line(stats, buf, sizeof(buf)) && !strncmp(buf, "STATS ", 6));
    CHECK(strstr(buf, " X ") != NULL);
    close(stats);
    puts("TEST_STATS");
    int fd = data_fd(listener, ctl, "B\n");
    CHECK(fd >= 0 && !line(fd, buf, sizeof(buf)) && !strncmp(buf, "LOCAL ", 6));
    static unsigned char sent[16384], reply[16384];
    for (unsigned i=0;i<sizeof(sent);i++) sent[i]=(unsigned char)(17*i+45);
    for (int i=0;i<16;i++) {
        sent[0]=(unsigned char)i;
        CHECK(write(fd, sent, sizeof(sent)) == sizeof(sent));
        CHECK(recv(fd, reply, sizeof(reply), MSG_WAITALL) == sizeof(reply));
        CHECK(memcmp(sent, reply, sizeof(sent)) == 0);
    }
    CHECK(write(fd,"S",1)==1);
    for (int i=0;i<64;i++) {
        sent[0]=(unsigned char)i;
        CHECK(recv(fd, reply, sizeof(reply), MSG_WAITALL) == sizeof(reply));
        CHECK(memcmp(sent, reply, sizeof(sent)) == 0);
    }
    close(fd);
    puts("IKIHAT_UML9_BRIDGE_OK");
    return 0;
}
