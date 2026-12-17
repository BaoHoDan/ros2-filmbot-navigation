// Linux / Raspberry Pi OS. Build commands in HUONG_DAN_STREAM_PI4.md.
#include <opencv2/opencv.hpp>
#include <arpa/inet.h>
#include <fcntl.h>
#include <linux/videodev2.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <unistd.h>
#include <algorithm>
#include <chrono>
#include <condition_variable>
#include <csignal>
#include <cstring>
#include <iomanip>
#include <iostream>
#include <memory>
#include <mutex>
#include <sstream>
#include <thread>

using namespace std::chrono_literals;
using Clock = std::chrono::steady_clock;
using Bytes = std::vector<uchar>;
using Jpeg = std::shared_ptr<const Bytes>;
volatile std::sig_atomic_t stopping = 0;
void stop(int) { stopping = 1; }

struct Options {
    std::string device = "0";
    int width = 1280, height = 720, fps = 30, quality = 80, port = 8000, flip = 2;
    int exposure = 220;  // 22ms (< 33ms) de khoa cung 30fps trong phong kin; dat 0 de dung auto exposure
    bool test = false, cameraJpeg = false;
};

Options parse(int argc, char **argv) {
    Options o;
    for (int i = 1; i < argc; ++i) {
        std::string key = argv[i];
        if (key == "--test-pattern") { o.test = true; continue; }
        if (key == "--camera-jpeg") { o.cameraJpeg = true; continue; }
        if (key == "--help" || key == "-h") {
            std::cout << "pi4_webcam_stream [--device ID|PATH] [--width W] [--height H] "
                         "[--fps N] [--quality 10..100] [--port PORT] [--flip -1|0|1] "
                         "[--exposure 0..1000] [--camera-jpeg] [--test-pattern]\n";
            std::exit(0);
        }
        if (++i == argc) throw std::invalid_argument("Thiếu giá trị cho " + key);
        std::string value = argv[i];
        if (key == "--device") { o.device = value; continue; }
        size_t used;
        int n = std::stoi(value, &used);
        if (used != value.size()) throw std::invalid_argument(value);
        if (key == "--width" && n > 0) o.width = n;
        else if (key == "--height" && n > 0) o.height = n;
        else if (key == "--fps" && n > 0) o.fps = n;
        else if (key == "--quality" && n >= 10 && n <= 100) o.quality = n;
        else if (key == "--port" && n >= 0 && n <= 65535) o.port = n;
        else if (key == "--flip" && n >= -1 && n <= 1) o.flip = n;
        else if (key == "--exposure" && n >= 0) o.exposure = n;
        else throw std::invalid_argument(key + " " + value);
    }
    return o;
}

struct State {
    std::mutex mutex;
    std::condition_variable changed, preview_changed;
    Jpeg latest, preview;
    uint64_t id = 0, preview_id = 0;
    int clients = 0, previews = 0, width = 0, height = 0;
    double fps = 0;
    bool ready = false;
};

Jpeg encode(const cv::Mat &img, int quality) {
    auto bytes = std::make_shared<Bytes>();
    if (!cv::imencode(".jpg", img, *bytes, {cv::IMWRITE_JPEG_QUALITY, quality})) return {};
    return bytes;
}

void capture(State &s, const Options &o) {
    cv::VideoCapture cam;
    bool raw = false, allowRaw = o.cameraJpeg;
    uint64_t tick = 0;
    int count = 0;
    auto since = Clock::now();
    while (!stopping) {
        auto start = Clock::now();
        try {
            int w = o.width, h = o.height;
            if (!o.test && !cam.isOpened()) {
                auto path = o.device;
                if (!path.empty() && path.find_first_not_of("0123456789") == path.npos)
                    path = "/dev/video" + path;
                if (!cam.open(path, cv::CAP_V4L2) && !cam.open(path))
                    throw std::runtime_error("Không mở được webcam");
                int mjpg = cv::VideoWriter::fourcc('M','J','P','G');
                cam.set(cv::CAP_PROP_FOURCC, mjpg);
                cam.set(cv::CAP_PROP_FRAME_WIDTH, w);
                cam.set(cv::CAP_PROP_FRAME_HEIGHT, h);
                cam.set(cv::CAP_PROP_FOURCC, mjpg);
                cam.set(cv::CAP_PROP_FPS, o.fps);
                // Dùng 3 buffer V4L2 (không dùng 1) để tránh kernel bỏ cách frame gây tụt từ 30 xuống 12 FPS
                cam.set(cv::CAP_PROP_BUFFERSIZE, 3);
                raw = allowRaw && cam.getBackendName() == "V4L2" &&
                      cam.get(cv::CAP_PROP_FOURCC) == mjpg &&
                      cam.set(cv::CAP_PROP_CONVERT_RGB, 0);

                // Grab 1 frame đầu để V4L2 chạy VIDIOC_STREAMON, sau đó mới áp dụng exposure/fps
                cam.grab();
                {
                    int vfd = ::open(path.c_str(), O_RDWR);
                    if (vfd >= 0) {
                        auto setCtrl = [vfd](uint32_t id, int32_t val) -> int {
                            struct v4l2_control c{};
                            c.id = id;
                            c.value = val;
                            return ::ioctl(vfd, VIDIOC_S_CTRL, &c);
                        };
                        auto getCtrl = [vfd](uint32_t id, int32_t &out) -> int {
                            struct v4l2_control c{};
                            c.id = id;
                            int r = ::ioctl(vfd, VIDIOC_G_CTRL, &c);
                            if (r == 0) out = c.value;
                            return r;
                        };
                        int r_prio = setCtrl(V4L2_CID_EXPOSURE_AUTO_PRIORITY, 0);
                        setCtrl(V4L2_CID_AUTOGAIN, 1);
                        int r_mode = -1, r_exp = -1;
                        int32_t exp_cur = -1, exp_min = -1, exp_max = -1;
                        struct v4l2_queryctrl qc{};
                        qc.id = V4L2_CID_EXPOSURE_ABSOLUTE;
                        if (::ioctl(vfd, VIDIOC_QUERYCTRL, &qc) == 0) {
                            exp_min = qc.minimum;
                            exp_max = qc.maximum;
                        }
                        if (o.exposure > 0) {
                            r_mode = setCtrl(V4L2_CID_EXPOSURE_AUTO, V4L2_EXPOSURE_MANUAL);
                            int32_t req = o.exposure;
                            if (exp_min >= 0 && exp_max > exp_min)
                                req = std::clamp(req, exp_min, exp_max);
                            r_exp = setCtrl(V4L2_CID_EXPOSURE_ABSOLUTE, req);
                        }
                        getCtrl(V4L2_CID_EXPOSURE_ABSOLUTE, exp_cur);
                        struct v4l2_format fmt{};
                        fmt.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
                        char fcc[5] = "????";
                        uint32_t pf = 0;
                        if (::ioctl(vfd, VIDIOC_G_FMT, &fmt) == 0) {
                            pf = fmt.fmt.pix.pixelformat;
                            fcc[0] = pf & 0xFF; fcc[1] = (pf >> 8) & 0xFF;
                            fcc[2] = (pf >> 16) & 0xFF; fcc[3] = (pf >> 24) & 0xFF;
                            fcc[4] = '\0';
                        }
                        struct v4l2_streamparm sp{};
                        sp.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
                        double actual_fps = 0.0;
                        if (::ioctl(vfd, VIDIOC_G_PARM, &sp) == 0 && sp.parm.capture.timeperframe.numerator > 0) {
                            actual_fps = (double)sp.parm.capture.timeperframe.denominator / sp.parm.capture.timeperframe.numerator;
                        }
                        std::ostringstream ivs;
                        for (uint32_t idx = 0; idx < 16 && pf != 0; ++idx) {
                            struct v4l2_frmivalenum fi{};
                            fi.index = idx;
                            fi.pixel_format = pf;
                            fi.width = fmt.fmt.pix.width;
                            fi.height = fmt.fmt.pix.height;
                            if (::ioctl(vfd, VIDIOC_ENUM_FRAMEINTERVALS, &fi) != 0) break;
                            if (fi.type == V4L2_FRMIVAL_TYPE_DISCRETE && fi.discrete.numerator > 0) {
                                if (idx > 0) ivs << ",";
                                ivs << (fi.discrete.denominator / fi.discrete.numerator);
                            } else if (fi.type == V4L2_FRMIVAL_TYPE_STEPWISE || fi.type == V4L2_FRMIVAL_TYPE_CONTINUOUS) {
                                ivs << "range(" << fi.stepwise.min.numerator << "/" << fi.stepwise.min.denominator
                                    << ".." << fi.stepwise.max.numerator << "/" << fi.stepwise.max.denominator << ")";
                                break;
                            }
                        }
                        std::cout << "[V4L2] fmt=" << fcc << " " << fmt.fmt.pix.width << "x" << fmt.fmt.pix.height
                                  << " raw=" << raw << " driver_fps=" << actual_fps
                                  << " hw_fps=[" << ivs.str() << "]"
                                  << " prio_rc=" << r_prio << " mode_rc=" << r_mode
                                  << " exp_rc=" << r_exp << " exp=" << exp_cur
                                  << "(" << exp_min << ".." << exp_max << ")" << std::endl;
                        ::close(vfd);
                    }
                }
            }
            bool needed;
            {
                std::lock_guard lock(s.mutex);
                needed = s.clients || !s.latest;
            }
            cv::Mat frame;
            Jpeg normal;
            if (!o.test) {
                if (!cam.grab()) throw std::runtime_error("Mất tín hiệu webcam");
                w = cam.get(cv::CAP_PROP_FRAME_WIDTH);
                h = cam.get(cv::CAP_PROP_FRAME_HEIGHT);
                if (needed && !cam.retrieve(frame)) throw std::runtime_error("Lỗi đọc ảnh");
            } else if (needed) {
                frame = cv::Mat(h, w, CV_8UC3, cv::Scalar(35,35,45));
                int x = tick * 12 % std::max(1, w - 120);
                cv::rectangle(frame, {x,h/2-40}, {x+120,h/2+40}, {0,200,120}, -1);
                cv::putText(frame, "PI4 TEST | " + std::to_string(tick), {30,55},
                            cv::FONT_HERSHEY_SIMPLEX, 1, {0,255,255}, 2);
            }
            if (needed) {
                if (raw) {
                    if (frame.type() != CV_8UC1 || !frame.isContinuous() || frame.total()<4 ||
                        frame.data[0]!=0xff || frame.data[1]!=0xd8) {
                        allowRaw = false;
                        throw std::runtime_error("Chuyển sang chế độ đọc ảnh OpenCV");
                    }
                    if (o.flip == 2)
                        normal = std::make_shared<Bytes>(frame.data, frame.data + frame.total());
                    if (!normal) frame = cv::imdecode(frame, cv::IMREAD_COLOR);
                }
                if (o.flip != 2) cv::flip(frame, frame, o.flip);
                if (!normal) normal = encode(frame, o.quality);
            }
            {
                std::lock_guard lock(s.mutex);
                s.ready = true;
                s.width = w; s.height = h;
                if (normal) {
                    s.latest = normal; ++s.id;
                    s.changed.notify_all();
                }
                ++count;
                double elapsed = std::chrono::duration<double>(start - since).count();
                if (elapsed >= 1) { s.fps = count / elapsed; count = 0; since = start; }
            }
            ++tick;
            if (o.test) std::this_thread::sleep_until(start + std::chrono::duration<double>(1.0/o.fps));
        } catch (const std::exception &e) {
            std::cerr << e.what() << '\n';
            cam.release();
            { std::lock_guard lock(s.mutex); s.ready = false; s.fps = 0; s.latest.reset(); s.preview.reset(); }
            for (int i=0; i<20 && !stopping; ++i) std::this_thread::sleep_for(100ms);
            since = Clock::now(); count = 0;
        }
    }
}

// Luồng riêng giải mã + xoay 180° ở độ phân giải 1/2 (640x360) cho preview trình duyệt/điện thoại
// KHÔNG BAO GIỜ chặn luồng capture() 30 FPS của laptop detect.
void preview_worker(State &s, const Options &o) {
    uint64_t last_src_id = 0;
    while (!stopping) {
        Jpeg src;
        {
            std::unique_lock lock(s.mutex);
            s.changed.wait_for(lock, 250ms, [&] {
                return stopping || (s.previews > 0 && s.latest && s.id != last_src_id);
            });
            if (stopping) break;
            if (s.previews <= 0 || !s.latest || s.id == last_src_id) continue;
            src = s.latest;
            last_src_id = s.id;
        }
        auto t0 = Clock::now();
        try {
            cv::Mat raw_buf(1, static_cast<int>(src->size()), CV_8UC1, const_cast<uchar*>(src->data()));
            cv::Mat img = cv::imdecode(raw_buf, cv::IMREAD_REDUCED_COLOR_2);
            if (!img.empty()) {
                cv::flip(img, img, -1);
                if (auto rot = encode(img, std::min(o.quality, 60))) {
                    std::lock_guard lock(s.mutex);
                    s.preview = rot;
                    ++s.preview_id;
                    s.preview_changed.notify_all();
                }
            }
        } catch (...) {
        }
        // Giới hạn preview tối đa ~15 FPS để giữ CPU Pi mát & nhường băng thông cho stream detect 30 FPS
        auto next_t = t0 + 65ms;
        if (Clock::now() < next_t && !stopping) std::this_thread::sleep_until(next_t);
    }
}

struct Socket {
    int fd;
    ~Socket() { close(fd); }
};

bool sendAll(int fd, const void *data, size_t size) {
    auto p = static_cast<const char *>(data);
    while (size && !stopping) {
        auto n = send(fd, p, size, MSG_NOSIGNAL);
        if (n <= 0) return false;
        p += n; size -= n;
    }
    return size == 0;
}

void serve(int fd, std::shared_ptr<State> state, int quality) {
    Socket socket{fd};
    timeval timeout{4,0};
    setsockopt(fd,SOL_SOCKET,SO_RCVTIMEO,&timeout,sizeof(timeout));
    setsockopt(fd,SOL_SOCKET,SO_SNDTIMEO,&timeout,sizeof(timeout));
    int one = 1;
    setsockopt(fd,IPPROTO_TCP,TCP_NODELAY,&one,sizeof(one));
    std::string request;
    while (request.find("\r\n\r\n") == request.npos) {
        char buf[2048];
        auto n = recv(fd,buf,sizeof(buf),0);
        if (n <= 0 || request.size() + n > 16384) return;
        request.append(buf,n);
    }
    std::istringstream lines(request);
    std::string method,path,line,agent;
    lines >> method >> path;
    path = path.substr(0,path.find('?'));
    std::getline(lines,line);
    while (std::getline(lines,line) && line != "\r") {
        auto sep = line.find(':');
        auto name = line.substr(0,sep);
        for (char &c : name) c = std::tolower(static_cast<unsigned char>(c));
        if (name == "user-agent" && sep != line.npos) {
            agent = line.substr(sep+1);
            agent.erase(0,agent.find_first_not_of(" \t"));
        }
    }
    auto write = [&](const std::string &msg){ return sendAll(fd,msg.data(),msg.size()); };
    auto header = [&](std::string status, std::string type, std::string length){
        return write("HTTP/1.1 "+status+"\r\nConnection: close\r\nCache-Control: no-store\r\nContent-Type: "+type+"\r\n"+length+"\r\n");
    };
    State &s = *state;
    if (method == "GET" && (path == "/video" || path == "/stream")) {
        bool preview = path == "/video" && agent.rfind("GroundPlaneStreamReader/",0) != 0;
        if (!header("200 OK","multipart/x-mixed-replace; boundary=frame","")) return;
        std::unique_lock lock(s.mutex);
        ++s.clients; s.previews += preview;
        if (preview) s.changed.notify_all();
        uint64_t last = 0;
        while (!stopping) {
            auto &cv = preview ? s.preview_changed : s.changed;
            bool got = cv.wait_for(lock, 1s, [&] {
                return preview ? (s.preview_id != last && s.preview)
                               : (s.id != last && s.latest);
            });
            if (!got) {
                pollfd peer{fd,POLLRDHUP,0};
                if (poll(&peer,1,0)>0) break;
                continue;
            }
            auto image = preview ? s.preview : s.latest;
            last = preview ? s.preview_id : s.id;
            lock.unlock();
            bool ok = write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: "+
                       std::to_string(image->size())+"\r\n\r\n") &&
                      sendAll(fd,image->data(),image->size()) && write("\r\n");
            lock.lock();
            if (!ok) break;
        }
        --s.clients; s.previews -= preview;
        return;
    }
    std::string status = "200 OK", type = "text/plain; charset=utf-8", body;
    Jpeg image;
    if (method != "GET") status = "405 Method Not Allowed";
    else if (path == "/") {
        type = "text/html; charset=utf-8";
        body = "<!doctype html><meta charset=utf-8><title>Webcam Pi 4</title>"
               "<h2>Webcam Raspberry Pi 4</h2><img style='max-width:100%' src='/video'>";
    } else if (path == "/snapshot.jpg") {
        std::lock_guard lock(s.mutex);
        if ((image = s.latest)) type = "image/jpeg";
        else { status = "503 Service Unavailable"; body = "Chưa có khung hình"; }
    } else if (path == "/health") {
        std::lock_guard lock(s.mutex);
        type = "application/json";
        std::ostringstream out;
        out << "{\"trang_thai\":\"" << (s.ready?"san_sang":"loi_camera")
            << "\",\"loi\":\"" << (s.ready?"":"Chưa đọc được webcam")
            << "\",\"do_phan_giai\":\"" << s.width << 'x' << s.height
            << "\",\"fps_camera\":" << std::fixed << std::setprecision(1) << s.fps
            << ",\"chat_luong_jpeg\":" << quality << ",\"so_ket_noi\":" << s.clients
            << ",\"so_preview\":" << s.previews
            << ",\"frame_id\":" << s.id << '}';
        body = out.str();
    } else status = "404 Not Found";
    auto size = image ? image->size() : body.size();
    if (header(status,type,"Content-Length: "+std::to_string(size)+"\r\n")) {
        if (image) sendAll(fd,image->data(),size);
        else write(body);
    }
}

int main(int argc, char **argv) try {
    auto o = parse(argc,argv);
    signal(SIGINT,stop); signal(SIGTERM,stop);
    Socket listener{socket(AF_INET,SOCK_STREAM,0)};
    int one = 1;
    setsockopt(listener.fd,SOL_SOCKET,SO_REUSEADDR,&one,sizeof(one));
    sockaddr_in addr{};
    addr.sin_family = AF_INET; addr.sin_port = htons(o.port);
    if (bind(listener.fd,(sockaddr*)&addr,sizeof(addr)) || listen(listener.fd,16))
        throw std::runtime_error(strerror(errno));
    socklen_t len = sizeof(addr);
    getsockname(listener.fd,(sockaddr*)&addr,&len);
    std::cout << "Webcam HTTP MJPEG, cổng " << ntohs(addr.sin_port) << std::endl;
    auto s = std::make_shared<State>();
    s->width = o.width; s->height = o.height;
    std::thread camera(capture,std::ref(*s),std::cref(o));
    std::thread previewer(preview_worker,std::ref(*s),std::cref(o));
    while (!stopping) {
        pollfd p{listener.fd,POLLIN,0};
        if (poll(&p,1,250)<=0) continue;
        int fd = accept(listener.fd,nullptr,nullptr);
        if (fd >= 0) {
            try { std::thread(serve,fd,s,o.quality).detach(); }
            catch (const std::system_error &) { close(fd); }
        }
    }
    s->changed.notify_all();
    s->preview_changed.notify_all();
    camera.join();
    previewer.join();
    return 0;
} catch (const std::exception &e) {
    std::cerr << e.what() << '\n';
    return 1;
}
