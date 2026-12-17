# The page is built by npm first (`npm run build`, the CI does it): the build needs the contract submodule and
# Docker Hub only gets the result. nginx without root, a read-only file system works (nginx writes to /tmp: a volume in the pod).
FROM nginxinc/nginx-unprivileged:1.31-alpine

COPY nginx.conf /etc/nginx/nginx.conf
COPY dist /usr/share/nginx/html

USER 10001:10001
EXPOSE 8080
