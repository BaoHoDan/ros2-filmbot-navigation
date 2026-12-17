// Nhận kết quả đo khoảng cách do main.py gửi qua UDP.
#include <arpa/inet.h>
#include <json-c/json.h>
#include <sys/socket.h>
#include <unistd.h>

#include <cerrno>
#include <charconv>
#include <cstdio>
#include <iostream>
#include <memory>
#include <string_view>

bool print_result(json_tokener* parser, const char* data, int length) {
    json_tokener_reset(parser);
    std::unique_ptr<json_object, decltype(&json_object_put)> result(
        json_tokener_parse_ex(parser, data, length), json_object_put);
    json_object* distance = nullptr;
    if (json_tokener_get_error(parser) != json_tokener_success ||
        json_tokener_get_parse_end(parser) != static_cast<size_t>(length) ||
        !json_object_is_type(result.get(), json_type_object) ||
        !json_object_object_get_ex(result.get(), "distance_cm", &distance)) {
        return false;
    }
    std::cout << json_object_to_json_string_ext(result.get(), JSON_C_TO_STRING_PLAIN)
              << std::endl;
    return true;
}

int main(int argc, char** argv) {
    int port = 8001;
    if (argc == 2 && std::string_view(argv[1]) == "--help") {
        std::cout << "pi_distance_receiver [--port 0..65535]\n";
        return 0;
    }
    if (argc != 1) {
        if (argc != 3 || std::string_view(argv[1]) != "--port") {
            std::cerr << "Cách dùng: pi_distance_receiver [--port 0..65535]\n";
            return 1;
        }
        std::string_view value(argv[2]);
        auto end = value.data() + value.size();
        auto parsed = std::from_chars(value.data(), end, port);
        if (parsed.ec != std::errc{} || parsed.ptr != end || port < 0 || port > 65535) {
            std::cerr << "Cổng UDP phải nằm trong khoảng 0 đến 65535\n";
            return 1;
        }
    }

    std::unique_ptr<json_tokener, decltype(&json_tokener_free)> parser(
        json_tokener_new(), json_tokener_free);
    if (!parser) return 1;
    json_tokener_set_flags(parser.get(), JSON_TOKENER_STRICT | JSON_TOKENER_VALIDATE_UTF8);
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) { std::perror("socket"); return 1; }
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(port);
    socklen_t size = sizeof(addr);
    if (bind(fd, reinterpret_cast<sockaddr*>(&addr), size) < 0 ||
        getsockname(fd, reinterpret_cast<sockaddr*>(&addr), &size) < 0) {
        std::perror("Mở cổng UDP");
        close(fd);
        return 1;
    }
    std::cout << "Đang nhận kết quả UDP ở cổng " << ntohs(addr.sin_port) << std::endl;
    char packet[4096];
    for (;;) {
        auto n = recv(fd, packet, sizeof(packet), MSG_TRUNC);
        if (n < 0) {
            if (errno == EINTR) continue;
            std::perror("recv");
            close(fd);
            return 1;
        }
        if (n > 0 && static_cast<size_t>(n) <= sizeof(packet))
            print_result(parser.get(), packet, static_cast<int>(n));
    }
}
